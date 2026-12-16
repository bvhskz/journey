package com.journey.infra.llm;

import com.journey.application.ConfigService;
import com.journey.domain.llm.LlmService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * LLM 适配器的超时热生效与未配置降级（阶段五 5.3）。
 */
class OpenAiCompatibleLlmAdapterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void timeoutReadsCurrentConfigOnEachCall() {
        ConfigService cfg = mock(ConfigService.class);
        given(cfg.llmTimeoutSeconds()).willReturn(30);
        OpenAiCompatibleLlmAdapter adapter = new OpenAiCompatibleLlmAdapter(
                "test-key", "https://example.invalid", "test-model", 5, mapper, cfg);

        assertThat(adapter.timeout().toSeconds()).isEqualTo(30);

        given(cfg.llmTimeoutSeconds()).willReturn(12);
        assertThat(adapter.timeout().toSeconds())
                .as("配置变更后 timeout() 必须返回当前生效值（无需重建适配器）")
                .isEqualTo(12);
    }

    @Test
    void fallbackTimeoutUsedWhenConfigServiceAbsent() {
        OpenAiCompatibleLlmAdapter adapter = new OpenAiCompatibleLlmAdapter(
                "", "https://example.invalid", "test-model", 7, mapper);

        assertThat(adapter.timeout().toSeconds()).isEqualTo(7);
        assertThat(adapter.available()).isFalse();
        LlmService.LlmResult result = adapter.completeJson("hi", 0.1);
        assertThat(result.degraded()).isTrue();
        assertThat(result.reason()).isEqualTo(LlmService.LlmResult.NOT_CONFIGURED);
    }
}
