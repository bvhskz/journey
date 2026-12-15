package com.journey.api.dto;

import java.time.OffsetDateTime;
import java.util.Map;

/**
 * 管理配置响应（契约 v5.0.0 {@code AdminConfigResp}）。
 *
 * <p><b>脱敏硬约束</b>：本结构<b>不含</b>邀请码、高德 Key、大模型 Key 的任何原值，
 * 只用布尔 {@code inviteConfigured} / {@code configured} 表示「是否已配置」。
 *
 * <p>七组字段与 {@code POST /api/admin/config/reload} 后返回的 {@code AdminReloadResp}
 * 一一对应；{@code configHash} 覆盖全部可调生效值。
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
            java.util.List<String> corsAllowedOrigins,
            AdminRateLimitConfig rateLimit) {
    }

    /** 入站/出站限流（沿用阶段三配置）。 */
    public record AdminRateLimitConfig(
            int ipPerMinute,
            int sharedQps,
            int poiQps,
            int routeQps) {
    }

    /** rules 组。 */
    public record AdminRulesConfig(
            AdminR11Config r11,
            AdminR21Config r21,
            AdminR31Config r31,
            AdminR41Config r41,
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

    /** scheduling 组。 */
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

    public record AdminExternalAmapConfig(int timeoutSeconds, int retry, boolean configured) {
    }

    public record AdminExternalLlmConfig(int timeoutSeconds, boolean fallbackTemplate,
                                         boolean configured) {
    }

    /** report 组。 */
    public record AdminReportConfig(int scoreCapDay, int scoreCapTrip) {
    }
}