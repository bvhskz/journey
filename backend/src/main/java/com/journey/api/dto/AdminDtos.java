package com.journey.api.dto;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 管理接口响应 DTO（契约 v5.0.0）。
 */
public final class AdminDtos {

    private AdminDtos() {
    }

    /** {@code POST /api/admin/config/reload} 响应。 */
    public record AdminReloadResp(String configHash, String rulesetVersion,
                                  OffsetDateTime loadedAt, boolean changed) {
    }

    /**
     * 规则统计项（{@code GET /api/admin/rule-stats}）。
     *
     * @param ruleCode           规则码，如 {@code "R2.3"}
     * @param runCount           命中该规则的<b>去重 run 数</b>
     * @param hitCount           该规则 finding 总数
     * @param failCount          FAIL 级条数
     * @param warnCount          WARN 级条数
     * @param falsePositiveCount 误报数（当前无标注来源，恒为 null）
     * @param avgLatencyMs       平均耗时（当前无数据来源，恒为 null）
     */
    public record AdminRuleStatsItem(
            String ruleCode,
            long runCount,
            long hitCount,
            long failCount,
            long warnCount,
            Long falsePositiveCount,
            Long avgLatencyMs) {
    }

    /** 规则统计响应。 */
    public record AdminRuleStatsResp(String from, String to, List<AdminRuleStatsItem> items) {
    }
}