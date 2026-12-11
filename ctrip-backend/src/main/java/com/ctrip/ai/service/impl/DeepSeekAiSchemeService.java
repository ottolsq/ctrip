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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DeepSeek AI 方案生成服务实现。
 *
 * <p>通过 DeepSeek 的 OpenAI 兼容接口（`POST /chat/completions`）调用
 * `deepseek-chat` 模型生成旅行方案，再将返回的 JSON 解析为标准化 {@link SchemeOutput}。
 *
 * <p>调用流程：
 * <pre>
 * AiSchemeRequest → PromptBuilder 构建 Prompt
 *                → RestClient 调用 https://api.deepseek.com/chat/completions
 *                → 清理 markdown 包裹
 *                → Jackson 解析 JSON → AiSchemeResponse
 *                → 转换为 SchemeOutput → 返回给调用方
 * </pre>
 *
 * <p>未配置 API key 时直接抛 {@link AiServiceException}，由调用方按
 * `app.ai.fallback-enabled` 决定是否回退到 mock 方案（见 BlindBoxSchemeServiceImpl）。
 */
@Service
public class DeepSeekAiSchemeService implements AiSchemeService {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekAiSchemeService.class);

    /** 单次请求的最大输出 token 数。 */
    private static final int MAX_TOKENS = 4096;

    /** 采样温度，与切换前保持一致。 */
    private static final double TEMPERATURE = 0.7;

    private final PromptBuilder promptBuilder;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    /** DeepSeek API key，通过环境变量 DEEPSEEK_API_KEY 注入。 */
    private final String apiKey;

    /** 模型名称，默认 deepseek-chat。 */
    private final String model;

    public DeepSeekAiSchemeService(
            PromptBuilder promptBuilder,
            ObjectMapper objectMapper,
            @Value("${app.ai.deepseek.api-key:}") String apiKey,
            @Value("${app.ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
            @Value("${app.ai.deepseek.model:deepseek-chat}") String model,
            @Value("${app.ai.deepseek.timeout-ms:60000}") int timeoutMs) {
        this.promptBuilder = promptBuilder;
        this.objectMapper = objectMapper;
        this.apiKey = apiKey;
        this.model = model;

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
            throw new AiServiceException("未配置 DeepSeek API key（环境变量 DEEPSEEK_API_KEY）");
        }

        // 1. 构建 User Prompt
        String userPrompt = promptBuilder.build(request);

        // 2. 调用 DeepSeek（OpenAI 兼容的 chat/completions）
        ChatRequest body = new ChatRequest(
                model,
                List.of(
                        new ChatMessage("system", SystemPrompts.TRAVEL_PLANNER),
                        new ChatMessage("user", userPrompt)),
                TEMPERATURE,
                MAX_TOKENS,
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
        } catch (Exception e) {
            throw new AiServiceException("DeepSeek API 调用失败", e);
        }

        // 3. 提取 AI 响应文本
        String content = extractContent(rawResponse);
        if (content == null || content.isBlank()) {
            throw new AiServiceException("AI 返回的响应为空");
        }

        log.debug("AI 原始响应: {}", content);

        // 4. 清理 markdown 代码块包裹（AI 常返回 ```json ... ```）
        content = stripMarkdownJson(content);

        // 5. 解析 JSON 为中间 DTO
        AiSchemeResponse aiResponse;
        try {
            aiResponse = objectMapper.readValue(content, AiSchemeResponse.class);
        } catch (Exception e) {
            log.error("AI JSON 解析失败, content={}", content);
            throw new AiServiceException("AI 返回的 JSON 格式不正确", e);
        }

        // 6. 转换为标准化输出
        return convert(aiResponse, request);
    }

    /**
     * 从 OpenAI 兼容响应中提取首条消息的文本内容。
     */
    private String extractContent(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(rawResponse);
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            return contentNode.isMissingNode() || contentNode.isNull() ? null : contentNode.asText();
        } catch (Exception e) {
            log.error("AI 响应解析失败, raw={}", rawResponse);
            return null;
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

    /** OpenAI 兼容接口的消息体。 */
    private record ChatMessage(String role, String content) {
    }

    /** OpenAI 兼容接口的请求体。 */
    private record ChatRequest(String model, List<ChatMessage> messages,
                               double temperature, int max_tokens, boolean stream) {
    }
}
