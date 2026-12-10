package com.journey.domain.validation.engine;

import java.util.Locale;

/**
 * 规则引擎配置：阈值、节奏预算、缓冲与兜底时长。
 *
 * <p>默认值为技术方案 v2.4 的初始值（绕行 1.20、覆盖率 0.50、缓冲 10 分钟、
 * 兜底 90 分钟、节奏 7/9/11 小时）；标定后由应用层注入新的 {@code EngineConfig}。
 */
public record EngineConfig(
        int easyBudgetMinutes,
        int standardBudgetMinutes,
        int compactBudgetMinutes,
        int defaultBufferMin,
        int fallbackDurationMin,
        double detourThreshold,
        double coverageThreshold,
        String rulesetVersion,
        String ruleVersion
) {

    public static EngineConfig defaults() {
        return new EngineConfig(
                7 * 60,
                9 * 60,
                11 * 60,
                10,
                90,
                1.20,
                0.50,
                "1.0.0",
                "1.0.0");
    }

    /** 节奏对应的单日预算分钟；未知节奏按 STANDARD 处理。 */
    public int paceBudgetMinutes(String pace) {
        if (pace == null) {
            return standardBudgetMinutes;
        }
        return switch (pace.toUpperCase(Locale.ROOT)) {
            case "EASY" -> easyBudgetMinutes;
            case "COMPACT" -> compactBudgetMinutes;
            default -> standardBudgetMinutes;
        };
    }
}
