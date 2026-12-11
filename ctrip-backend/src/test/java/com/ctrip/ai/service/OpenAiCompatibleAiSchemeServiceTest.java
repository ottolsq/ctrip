package com.ctrip.ai.service;

import com.ctrip.ai.dto.AiSchemeRequest;
import com.ctrip.ai.dto.SchemeOutput;
import com.ctrip.ai.exception.AiServiceException;
import com.ctrip.ai.prompt.PromptBuilder;
import com.ctrip.ai.service.impl.OpenAiCompatibleAiSchemeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenAiCompatibleAiSchemeService 的行为测试。
 *
 * <p>不依赖外网：用 JDK 自带的 {@link HttpServer} 起一个本地 OpenAI 兼容端点，
 * 验证 base-url 拼接、鉴权头、模型名、max_tokens 与响应解析；
 * 另覆盖「未配置 key」与「输出被 max_tokens 截断」两条失败路径。
 */
class OpenAiCompatibleAiSchemeServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SCHEME_JSON = """
            {"destination":"杭州","theme":"自然风光","days":2,
             "itinerary":{"day1":{"title":"抵达杭州","activities":["西湖","灵隐寺"]}},
             "hotel":{"name":"湖畔酒店","address":"西湖区","rating":4.6},
             "transport":{"type":"高铁","departureTime":"08:00","description":"上海虹桥出发"},
             "budget":{"total":2000,"transport":600,"hotel":800,"food":400,"tickets":200}}
            """;

    private static OpenAiCompatibleAiSchemeService service(String apiKey) {
        return new OpenAiCompatibleAiSchemeService(new PromptBuilder(), MAPPER, apiKey,
                "https://api.deepseek.com", "deepseek-chat", 60_000, 8192);
    }

    private static AiSchemeRequest request() {
        return new AiSchemeRequest("上海", "STANDARD", "自然风光", 2, null, null, null);
    }

    @Test
    @DisplayName("未配置 API key：直接抛 AiServiceException，提示 AI_API_KEY")
    void generateWithoutApiKeyThrows() {
        AiServiceException ex = assertThrows(AiServiceException.class,
                () -> service("").generate(request()));
        assertTrue(ex.getMessage().contains("AI_API_KEY"));
    }

    @Test
    @DisplayName("API key 为空白字符：按未配置处理")
    void generateWithBlankApiKeyThrows() {
        AiServiceException ex = assertThrows(AiServiceException.class,
                () -> service("   ").generate(request()));
        assertTrue(ex.getMessage().contains("AI_API_KEY"));
    }

    @Test
    @DisplayName("base-url 带 /v1 时拼接为 /v1/chat/completions，并带上模型名、max_tokens 与鉴权头")
    void callsChatCompletionsUnderBaseUrlPath() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();

        HttpServer server = startServer(path, authorization, requestBody, SCHEME_JSON, "stop");
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleAiSchemeService svc = new OpenAiCompatibleAiSchemeService(
                    new PromptBuilder(), MAPPER, "test-key",
                    "http://127.0.0.1:" + port + "/v1", "gpt-4.1", 10_000, 8192);

            SchemeOutput output = svc.generate(request());

            assertEquals("/v1/chat/completions", path.get());
            assertEquals("Bearer test-key", authorization.get());
            assertTrue(requestBody.get().contains("\"model\":\"gpt-4.1\""),
                    "请求体应包含配置的模型名: " + requestBody.get());
            assertTrue(requestBody.get().contains("\"max_tokens\":8192"),
                    "请求体应包含配置的 max_tokens: " + requestBody.get());
            assertEquals("杭州", output.destination());
            assertEquals(2, output.days());
            assertNotNull(output.itinerary().get("day1"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("base-url 不带路径时拼接为 /chat/completions")
    void callsChatCompletionsAtRoot() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        HttpServer server = startServer(path, new AtomicReference<>(), new AtomicReference<>(),
                SCHEME_JSON, "stop");
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleAiSchemeService svc = new OpenAiCompatibleAiSchemeService(
                    new PromptBuilder(), MAPPER, "test-key",
                    "http://127.0.0.1:" + port, "deepseek-chat", 10_000, 8192);

            svc.generate(request());

            assertEquals("/chat/completions", path.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("finish_reason=length：提示输出被截断，并指出调大 AI_MAX_TOKENS")
    void truncatedOutputThrowsWithActionableMessage() throws Exception {
        HttpServer server = startServer(new AtomicReference<>(), new AtomicReference<>(),
                new AtomicReference<>(), "{\"destination\":\"杭", "length");
        try {
            int port = server.getAddress().getPort();
            OpenAiCompatibleAiSchemeService svc = new OpenAiCompatibleAiSchemeService(
                    new PromptBuilder(), MAPPER, "test-key",
                    "http://127.0.0.1:" + port, "deepseek-flash", 10_000, 8192);

            AiServiceException ex = assertThrows(AiServiceException.class,
                    () -> svc.generate(request()));

            assertTrue(ex.getMessage().contains("截断"), ex.getMessage());
            assertTrue(ex.getMessage().contains("AI_MAX_TOKENS"), ex.getMessage());
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer startServer(AtomicReference<String> path,
                                          AtomicReference<String> authorization,
                                          AtomicReference<String> requestBody,
                                          String content,
                                          String finishReason) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            Map<String, Object> message = new HashMap<>();
            message.put("role", "assistant");
            message.put("content", content);
            Map<String, Object> choice = new HashMap<>();
            choice.put("message", message);
            choice.put("finish_reason", finishReason);

            byte[] body = MAPPER.writeValueAsBytes(Map.of("choices", List.of(choice)));

            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }
}
