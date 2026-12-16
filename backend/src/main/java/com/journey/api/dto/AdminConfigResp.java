package com.journey.api.dto;


import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * 管理配置响应（契约 v5.0.0 {@code AdminConfigResp}）。
 *
 * <p><b>脱敏硬约束</b>：本结构<b>不含</b>邀请码、高德 Key、大模型 Key 的任何原值，
 * 只用布尔 {@code inviteConfigured} / {@code configured} 表示「是否已配置」。
 *
 * <p><b>字段名对齐契约</b>（评审 PR #48 阻塞项 3）：
 * {@code rules} 子键必须是 {@code r1_1 / r2_1 / r3_1 / r4_1}（下划线），
 * {@code external.amap.retryTotalAttempts}，{@code app.rateLimit} 五字段。
 * 这里用 {@code @JsonProperty} 显式钉死，避免 Java 命名习惯漂移。
 */
public record AdminConfigResp(
        String rulesetVersion,
        String configHash,
        OffsetDateTime loadedAt,
        AdminAppConfig app,
        AdminRulesConfig rules,
        AdminSchedulingConfig scheduling,
        AdminValidationConfig validation,
        AdminCacheConfig cache,
        AdminExternalConfig external,
        AdminReportConfig report) {

    /** app 组：邀请码是否已配置（不回显）、CORS 白名单、限流。 */
    public record AdminAppConfig(
            boolean inviteConfigured,
            List<String> corsAllowedOrigins,
            AdminRateLimitConfig rateLimit) {
    }

    /**
     * 入站/出站限流（契约五字段）。
     *
     * @param sharedQps         出站共享 QPS（POI + 路线）
     * @param ipPerMinute       单 IP 每分钟入站配额
     * @param globalPerMinute   全局每分钟入站配额
     * @param inboundEnabled    入站限流是否启用
     * @param trustProxyHeaders 是否信任 X-Forwarded-For
     */
    public record AdminRateLimitConfig(
            int sharedQps,
            int ipPerMinute,
            int globalPerMinute,
            boolean inboundEnabled,
            boolean trustProxyHeaders) {
    }

    /**
     * rules 组。
     *
     * <p><b>键名必须与契约完全一致</b>：{@code r1_1 / r2_1 / r3_1 / r4_1}（下划线）。
     * Jackson 3 下 record 的<b>组件名直接成为 JSON 键</b>，且该版本没有
     * {@code @JsonProperty} 注解可用——所以直接把组件命名成契约键名，
     * 既省掉映射层，也不会因序列化配置漂移。
     */
    public record AdminRulesConfig(
            AdminR11Config r1_1,
            AdminR21Config r2_1,
            AdminR31Config r3_1,
            AdminR41Config r4_1,
            AdminPaceBudgetHours paceBudgetHours,
            int fallbackDurationMin,
            int bufferMin,
            int maxItemsPerDay,
            int maxDays,
            Map<String, Boolean> switches) {
    }

    public record AdminR11Config(double similarityThreshold, int topN) {
    }

    public record AdminR21Config(int commuteDeviationMin) {
    }

    public record AdminR31Config(double detourThreshold) {
    }

    public record AdminR41Config(double coverageThreshold) {
    }

    /** 节奏预算（小时）。 */
    public record AdminPaceBudgetHours(int EASY, int STANDARD, int COMPACT) {
    }

    /** scheduling 组；{@code transportMode} 限定为枚举三值。 */
    public record AdminSchedulingConfig(String defaultDayStart, String transportMode) {
    }

    /** validation 组。 */
    public record AdminValidationConfig(int maxRepairIterations, int idempotencyWindowSeconds) {
    }

    /** cache 组。 */
    public record AdminCacheConfig(int l1TtlMinutes, int l1MaxSize, int negativeTtlMinutes) {
    }

    /** external 组：只给超时/重试/回退与「是否配置 Key」，<b>不给 Key</b>。 */
    public record AdminExternalConfig(AdminExternalAmapConfig amap, AdminExternalLlmConfig llm) {
    }

    /**
     * 高德连接参数。
     *
     * <p>注意契约字段是 {@code retryTotalAttempts}（总尝试次数，含首次），
     * 不是「重试次数」——语义已在配置层统一成「总尝试次数」。
     */
    public record AdminExternalAmapConfig(
            boolean configured,
            int timeoutSeconds,
            int retryTotalAttempts) {
    }

    public record AdminExternalLlmConfig(int timeoutSeconds, boolean fallbackTemplate,
                                         boolean configured) {
    }

    /** report 组。 */
    public record AdminReportConfig(int scoreCapDay, int scoreCapTrip) {
    }
}