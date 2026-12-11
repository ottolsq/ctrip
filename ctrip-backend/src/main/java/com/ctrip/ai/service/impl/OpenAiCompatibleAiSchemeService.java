package com.ctrip.ai.service.impl;

import com.ctrip.ai.dto.AiSchemeRequest;
import com.ctrip.ai.dto.AiSchemeResponse;
import com.ctrip.ai.dto.SchemeOutput;
import com.ctrip.ai.exception.AiServiceException;
import com.ctrip.ai.prompt.PromptBuilder;
import com.ctrip.ai.prompt.SystemPrompts;
import com.ctrip.ai.service.AiSchemeService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容接口的 AI 方案生成服务实现。
 *
 * <p>通过 {@code POST {base-url}/chat/completions} 调用兼容 OpenAI 协议的模型
 * （DeepSeek、OpenAI、通义千问兼容模式、Kimi 等），再把返回的 JSON 解析为
 * 标准化 {@link SchemeOutput}。厂商与模型完全由配置决定：
 * <ul>
 *   <li>{@code app.ai.base-url}（环境变量 {@code AI_BASE_URL}）：服务地址，OpenAI 需要带 {@code /v1}</li>
 *   <li>{@code app.ai.model}（环境变量 {@code AI_MODEL}）：模型名，如 {@code deepseek-chat}、{@code gpt-4.1}</li>
 *   <li>{@code app.ai.api-key}（环境变量 {@code AI_API_KEY}）：对应的 API key</li>
 * </ul>
 *
 * <p>调用流程：
 * <pre>
 * AiSchemeRequest → PromptBuilder 构建 Prompt
 *                → RestClient 调用 {base-url}/chat/completions
 *                → 清理 markdown 包裹
 *                → Jackson 解析 JSON → AiSchemeResponse
 *                → 转换为 SchemeOutput → 返回给调用方
 * </pre>
 *
 * <p>未配置 API key 时直接抛 {@link AiServiceException}，由调用方按
 * app.ai.fallback-enabled 决定是否回退到 mock 方案（见 BlindBoxSchemeServiceImpl）。
 */
@Service
public class OpenAiCompatibleAiSchemeService implements AiSchemeService {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleAiSchemeService.class);

    /** 采样温度，与切换前保持一致。 */
    private static final double TEMPERATURE = 0.7;

    private final PromptBuilder promptBuilder;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    /** API key，通过环境变量 AI_API_KEY 注入。 */
    private final String apiKey;

    /** 接口基地址，用于日志与错误提示。 */
    private final String baseUrl;

    /** 模型名称，默认 deepseek-chat。 */
    private final String model;

    /**
     * 单次请求的最大输出 token 数。
     *
     * <p>推理型模型（如 deepseek-flash）会先输出 reasoning_content，同样计入
     * 这个上限；太小会在 JSON 中途被截断（finish_reason=length），因此默认给到 8192。
     */
    private final int maxTokens;

    public OpenAiCompatibleAiSchemeService(
            PromptBuilder promptBuilder,
            ObjectMapper objectMapper,
            @Value("${app.ai.api-key:}") String apiKey,
            @Value("${app.ai.base-url:https://api.deepseek.com}") String baseUrl,
            @Value("${app.ai.model:deepseek-chat}") String model,
            @Value("${app.ai.timeout-ms:60000}") int timeoutMs,
            @Value("${app.ai.max-tokens:8192}") int maxTokens) {
        this.promptBuilder = promptBuilder;
        this.objectMapper = objectMapper;
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
        this.maxTokens = maxTokens;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(10_000);
        requestFactory.setReadTimeout(timeoutMs);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public SchemeOutput generate(AiSchemeRequest request) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiServiceException("未配置 AI API key（环境变量 AI_API_KEY）");
        }

        // 1. 构建 User Prompt
        String userPrompt = promptBuilder.build(request);

        // 2. 调用 OpenAI 兼容的 chat/completions
        ChatRequest body = new ChatRequest(
                model,
                List.of(
                        new ChatMessage("system", SystemPrompts.TRAVEL_PLANNER),
                        new ChatMessage("user", userPrompt)),
                TEMPERATURE,
                maxTokens,
                false);

        String rawResponse;
        try {
            rawResponse = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            // 4xx/5xx：记录状态码与响应体，便于排查 key 无效、模型名写错、余额不足等问题
            log.error("AI 接口返回错误状态: url={}/chat/completions, status={}, model={}, body={}",
                    baseUrl, e.getStatusCode(), model, abbreviate(e.getResponseBodyAsString()));
            throw new AiServiceException("AI 服务返回错误状态 HTTP " + e.getStatusCode().value(), e);
        } catch (Exception e) {
            log.error("AI 接口调用异常: url={}/chat/completions, model={}", baseUrl, model, e);
            throw new AiServiceException("AI 服务调用失败", e);
        }

        // 3. 提取 AI 响应文本与结束原因
        ChatResult result = extractResult(rawResponse);
        String content = result.content();
        if (content == null || content.isBlank()) {
            throw new AiServiceException("AI 返回的响应为空");
        }
        // 推理型模型的 reasoning_content 与正式回答共享输出预算；被截断时 JSON 必然不完整，
        // 这里给出可执行的提示，避免调用方只看到笼统的“JSON 格式不正确”。
        if ("length".equals(result.finishReason())) {
            throw new AiServiceException("AI 输出被截断（finish_reason=length，max_tokens="
                    + maxTokens + "），请调大 AI_MAX_TOKENS 或换用非推理模型");
        }

        log.debug("AI 原始响应: {}", content);

        // 4. 清理 markdown 代码块包裹（AI 常返回 ```json ... ```）
        content = stripMarkdownJson(content);

        // 5. 解析 JSON 为中间 DTO
        AiSchemeResponse aiResponse;
        try {
            aiResponse = objectMapper.readValue(content, AiSchemeResponse.class);
        } catch (Exception e) {
            log.error("AI JSON 解析失败, model={}, content={}", model, content, e);
            throw new AiServiceException("AI 返回的 JSON 格式不正确", e);
        }

        // 6. 转换为标准化输出
        return convert(aiResponse, request);
    }

    /**
     * 从 OpenAI 兼容响应中提取首条消息的文本内容与结束原因。
     *
     * <p>finish_reason 为 "length" 表示输出被 max_tokens 截断，调用方据此给出明确提示。
     */
    private ChatResult extractResult(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return new ChatResult(null, null);
        }
        try {
            JsonNode root = objectMapper.readTree(rawResponse);
            JsonNode choice = root.path("choices").path(0);
            JsonNode contentNode = choice.path("message").path("content");
            String content = contentNode.isMissingNode() || contentNode.isNull()
                    ? null : contentNode.asText();
            JsonNode finishNode = choice.path("finish_reason");
            String finishReason = finishNode.isMissingNode() || finishNode.isNull()
                    ? null : finishNode.asText();
            return new ChatResult(content, finishReason);
        } catch (Exception e) {
            log.error("AI 响应解析失败, raw={}", abbreviate(rawResponse));
            return new ChatResult(null, null);
        }
    }

    /**
     * 清理 AI 返回的 markdown 代码块包裹。
     *
     * <p>AI 经常返回 ```json { ... } ``` 格式，需要剥离外层才能直接解析 JSON。
     */
    private String stripMarkdownJson(String content) {
        String trimmed = content.trim();
        if (trimmed.startsWith("```json")) {
            int end = trimmed.indexOf("```", 7);
            if (end > 0) {
                return trimmed.substring(7, end).trim();
            }
        } else if (trimmed.startsWith("```")) {
            int end = trimmed.indexOf("```", 3);
            if (end > 0) {
                return trimmed.substring(3, end).trim();
            }
        }
        return trimmed;
    }

    /**
     * 将 AI 原始响应转换为标准化的 SchemeOutput。
     */
    private SchemeOutput convert(AiSchemeResponse ai, AiSchemeRequest request) {
        Map<String, SchemeOutput.DayPlan> itinerary = new LinkedHashMap<>();
        if (ai.itinerary() != null) {
            ai.itinerary().forEach((dayKey, dayPlan) -> itinerary.put(dayKey,
                    new SchemeOutput.DayPlan(dayPlan.title(), dayPlan.activities())));
        }

        String destination = request.destination() != null
                ? request.destination() : ai.destination();
        Long destinationId = request.destinationId() != null
                ? request.destinationId() : resolveDestinationId(destination);

        return new SchemeOutput(
                destination,
                destinationId,
                ai.theme(),
                ai.days(),
                itinerary,
                ai.hotel() != null
                        ? new SchemeOutput.HotelInfo(ai.hotel().name(), ai.hotel().address(), ai.hotel().rating())
                        : null,
                ai.transport() != null
                        ? new SchemeOutput.TransportInfo(ai.transport().type(), ai.transport().departureTime(), ai.transport().description())
                        : null,
                ai.budget() != null
                        ? new SchemeOutput.BudgetInfo(ai.budget().total(), ai.budget().transport(), ai.budget().hotel(), ai.budget().food(), ai.budget().tickets())
                        : null
        );
    }

    /**
     * 根据目的地名称生成一个伪唯一 ID（用于前端展示，非严格数据库 FK）。
     */
    private Long resolveDestinationId(String destination) {
        if (destination == null) {
            return null;
        }
        return (long) Math.abs(destination.hashCode()) % 1000;
    }

    /** 截断过长的日志文本，避免把整段响应打进日志。 */
    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 500 ? text : text.substring(0, 500) + "...";
    }

    /** 首条 choice 的正文与结束原因。 */
    private record ChatResult(String content, String finishReason) {
    }

    /** OpenAI 兼容接口的消息体。 */
    private record ChatMessage(String role, String content) {
    }

    /** OpenAI 兼容接口的请求体。 */
    private record ChatRequest(String model, List<ChatMessage> messages,
                               double temperature, int max_tokens, boolean stream) {
    }
}
