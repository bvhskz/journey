package com.journey.infra.llm;

import com.journey.application.ConfigService;
import com.journey.domain.llm.LlmService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * OpenAI 兼容协议的大模型适配器（DeepSeek / Qwen / 通义均兼容此格式）。
 *
 * <p><b>密钥红线</b>：Key / BaseUrl / Model 只从环境变量读取，
 * <b>不写入仓库、不写入 application.yml 默认值、不打印到日志</b>。
 * 未配置 Key 时 {@link #available()} 返回 false，调用方直接走降级，不发请求。
 *
 * <p><b>超时</b>：默认 30 秒，可由 {@code LLM_TIMEOUT_SECONDS} 作为兜底；
 * 阶段五 5.3 起优先从 {@code ConfigService.llmTimeoutSeconds()} 读取（每次请求取当前值，
 * 支持 reload 热生效）。超时或任何异常都返回 {@link LlmResult#degraded}，
 * <b>不抛异常、不重试</b>；是否允许模板降级由调用方按
 * {@code ConfigService.llmFallbackTemplate()} 决定。
 */
@Component
public class OpenAiCompatibleLlmAdapter implements LlmService {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleLlmAdapter.class);

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    /** 兜底超时（配置服务不可用时使用，来自 LLM_TIMEOUT_SECONDS）。 */
    private final Duration fallbackTimeout;
    /** 配置服务可用时优先读 llm.timeout-seconds（热生效）。 */
    private final ConfigService configService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public OpenAiCompatibleLlmAdapter(
            @Value("${LLM_API_KEY:}") String apiKey,
            @Value("${LLM_BASE_URL:https://api.deepseek.com}") String baseUrl,
            @Value("${LLM_MODEL:deepseek-chat}") String model,
            @Value("${LLM_TIMEOUT_SECONDS:30}") long timeoutSeconds,
            ObjectMapper objectMapper,
            ObjectProvider<ConfigService> configServiceProvider) {
        this(apiKey, baseUrl, model, timeoutSeconds, objectMapper,
                configServiceProvider == null ? null : configServiceProvider.getIfAvailable());
    }

    /** 兼容旧调用/测试（无 ConfigService，使用 LLM_TIMEOUT_SECONDS 兜底）。 */
    public OpenAiCompatibleLlmAdapter(String apiKey, String baseUrl, String model,
                                      long timeoutSeconds, ObjectMapper objectMapper) {
        this(apiKey, baseUrl, model, timeoutSeconds, objectMapper, (ConfigService) null);
    }

    /** 测试用：直接注入 ConfigService 验证超时热生效。 */
    OpenAiCompatibleLlmAdapter(String apiKey, String baseUrl, String model,
                               long timeoutSeconds, ObjectMapper objectMapper,
                               ConfigService configService) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = normalizeBase(baseUrl);
        this.model = model == null || model.isBlank() ? "deepseek-chat" : model.trim();
        this.fallbackTimeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        this.configService = configService;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.fallbackTimeout).build();
        // 只记录是否配置，绝不记录 Key 内容
        log.info("LLM adapter ready: configured={}, model={}, fallbackTimeout={}s",
                available(), this.model, this.fallbackTimeout.toSeconds());
    }

    @Override
    public LlmResult completeJson(String prompt, double temperature) {
        if (!available()) {
            return LlmResult.degraded(LlmResult.NOT_CONFIGURED);
        }
        Duration requestTimeout = timeout();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/chat/completions"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(buildRequestBody(prompt, temperature)))
                    .build();

            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() / 100 != 2) {
                log.warn("LLM http status {} (body omitted)", response.statusCode());
                return LlmResult.degraded(LlmResult.NETWORK_ERROR);
            }
            String content = extractContent(response.body());
            if (content == null || content.isBlank()) {
                log.warn("LLM returned empty content");
                return LlmResult.degraded(LlmResult.BAD_OUTPUT);
            }
            return LlmResult.ok(content);
        } catch (java.net.http.HttpTimeoutException ex) {
            log.warn("LLM timeout after {}s", requestTimeout.toSeconds());
            return LlmResult.degraded(LlmResult.TIMEOUT);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return LlmResult.degraded(LlmResult.NETWORK_ERROR);
        } catch (Exception ex) {
            // 仅记录异常类型，避免把请求头等敏感信息带进日志
            log.warn("LLM call failed: {}", ex.getClass().getSimpleName());
            return LlmResult.degraded(LlmResult.NETWORK_ERROR);
        }
    }

    @Override
    public String modelId() {
        return model;
    }

    @Override
    public boolean available() {
        return !apiKey.isEmpty();
    }

    @Override
    public Duration timeout() {
        if (configService != null) {
            return Duration.ofSeconds(Math.max(1, configService.llmTimeoutSeconds()));
        }
        return fallbackTimeout;
    }

    // ------------------------------------------------------------ 内部

    private String buildRequestBody(String prompt, double temperature) throws JacksonException {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", temperature);
        body.put("response_format", Map.of("type", "json_object"));
        body.put("messages", java.util.List.of(
                Map.of("role", "user", "content", prompt)));
        return objectMapper.writeValueAsString(body);
    }

    /** 从 OpenAI 兼容响应中取 {@code choices[0].message.content}。 */
    private String extractContent(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode choices = root.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                return null;
            }
            JsonNode message = choices.get(0).get("message");
            if (message == null) {
                return null;
            }
            JsonNode content = message.get("content");
            return content == null || content.isNull() ? null : content.asString(null);
        } catch (JacksonException ex) {
            return null;
        }
    }

    private static String normalizeBase(String raw) {
        String value = raw == null || raw.isBlank() ? "https://api.deepseek.com" : raw.trim();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}