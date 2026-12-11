package com.ctrip.ai.service;

import com.ctrip.ai.dto.AiSchemeRequest;
import com.ctrip.ai.exception.AiServiceException;
import com.ctrip.ai.service.impl.DeepSeekAiSchemeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DeepSeekAiSchemeService 的基础行为测试。
 *
 * <p>只覆盖「未配置 key」这一无需外网的路径：此时必须抛
 * {@link AiServiceException}，由 BlindBoxSchemeServiceImpl 依据
 * app.ai.fallback-enabled 回退到 mock 方案。
 */
class DeepSeekAiSchemeServiceTest {

    private static DeepSeekAiSchemeService service(String apiKey) {
        // PromptBuilder 在未配置 key 的分支不会被使用，传 null 即可
        return new DeepSeekAiSchemeService(null, new ObjectMapper(), apiKey,
                "https://api.deepseek.com", "deepseek-chat", 60_000);
    }

    private static AiSchemeRequest request() {
        return new AiSchemeRequest("上海", "STANDARD", "自然风光", null, null, null, null);
    }

    @Test
    @DisplayName("未配置 API key：直接抛 AiServiceException，提示 DEEPSEEK_API_KEY")
    void generateWithoutApiKeyThrows() {
        AiServiceException ex = assertThrows(AiServiceException.class,
                () -> service("").generate(request()));
        assertTrue(ex.getMessage().contains("DEEPSEEK_API_KEY"));
    }

    @Test
    @DisplayName("API key 为空白字符：按未配置处理")
    void generateWithBlankApiKeyThrows() {
        AiServiceException ex = assertThrows(AiServiceException.class,
                () -> service("   ").generate(request()));
        assertTrue(ex.getMessage().contains("DEEPSEEK_API_KEY"));
    }
}
