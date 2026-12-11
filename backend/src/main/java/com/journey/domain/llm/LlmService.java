package com.journey.domain.llm;

import java.time.Duration;

/**
 * 大模型调用的领域接缝。
 *
 * <p>只暴露「给定提示词，返回结构化 JSON 文本」这一能力；具体供应商（DeepSeek / OpenAI 兼容等）
 * 由 {@code infra} 层实现。上层不感知 HTTP 细节，便于测试注入 fake。
 *
 * <p><b>约定</b>：
 * <ul>
 *   <li><b>不抛 5xx</b>：任何失败（未配置 Key、超时、网络错误、输出不合法）都以
 *       {@link LlmResult#degraded()} 返回，由调用方决定降级策略</li>
 *   <li><b>不重试</b>：重试会增加尾延迟，超时即降级</li>
 *   <li><b>不阻塞整单</b>：超时上限由实现控制，默认 30 秒</li>
 *   <li><b>不含密钥</b>：日志与返回值中不得出现 API Key</li>
 * </ul>
 */
public interface LlmService {

    /**
     * 请求模型输出 JSON。
     *
     * @param prompt       完整提示词（含输出格式约束）
     * @param temperature  采样温度；结构化输出建议 0–0.3 以保证确定性
     * @return 调用结果，永不抛异常
     */
    LlmResult completeJson(String prompt, double temperature);

    /** 实现名称与模型标识，用于 datasourceVersions（不含 Key）。 */
    String modelId();

    /** 当前是否具备可用配置（Key / BaseUrl）。 */
    boolean available();

    /** 超时上限。 */
    Duration timeout();

    /**
     * 调用结果。
     *
     * @param json     模型输出的原始文本（未解析）；degraded 时为 null
     * @param degraded 是否降级（未配置 / 超时 / 网络失败 / 输出非 JSON）
     * @param reason   降级原因码，便于日志排查；成功时为 null
     */
    record LlmResult(String json, boolean degraded, String reason) {

        public static LlmResult ok(String json) {
            return new LlmResult(json, false, null);
        }

        public static LlmResult degraded(String reason) {
            return new LlmResult(null, true, reason);
        }

        // 降级原因码（写入日志，不进响应体）
        public static final String NOT_CONFIGURED = "LLM_NOT_CONFIGURED";
        public static final String TIMEOUT = "LLM_TIMEOUT";
        public static final String NETWORK_ERROR = "LLM_NETWORK_ERROR";
        public static final String BAD_OUTPUT = "LLM_BAD_OUTPUT";
        public static final String DISABLED = "LLM_DISABLED";
    }
}