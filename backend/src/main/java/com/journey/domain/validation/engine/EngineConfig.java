package com.journey.domain.validation.engine;

import java.util.Locale;

/**
 * 规则引擎配置：阈值、节奏预算、缓冲与兜底时长。
 *
 * <p>默认值为技术方案 v2.4 的初始值（绕行 1.20、覆盖率 0.50、缓冲 10 分钟、
 * 兜底 90 分钟、节奏 7/9/11 小时）；标定后由应用层注入新的 {@code EngineConfig}。
 *
 * <p><b>阶段三 3.4 扩展</b>：新增 R1.1 相似度阈值（详设 3.2.5 初始值 0.6）、
 * R2.1 通勤偏差阈值（详设 3.3.5 口径 10 分钟）与四个规则开关。
 * 这些字段由 {@code ConfigService.effective()} 提供，A 的 3.5 消费同一对象，
 * {@code ValidationEngine} 构造也拿到同一份配置——<b>不存在第二套阈值</b>。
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
        String ruleVersion,
        // ---- 阶段三 3.4：联网 / 相似度规则配置（ConfigService 统一来源，A 的 3.5 消费）----
        /** R1.1 相似度阈值；候选 POI 的最高相似度低于该值判 fail（疑似虚构）。详设 3.2.5 初始值 0.6。 */
        double similarityThreshold,
        /** R2.1 通勤偏差阈值（分钟）。详设 3.3.5 口径 10。 */
        int commuteDeviationThreshold,
        /** R1.1 开关（相似度 / 虚构检测）。 */
        boolean ruleR11Enabled,
        /** R1.2 开关。 */
        boolean ruleR12Enabled,
        /** R2.1 开关（声明通勤偏差）。 */
        boolean ruleR21Enabled,
        /** R2.2 开关（请求时刻冲突）。 */
        boolean ruleR22Enabled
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
                "1.0.0",
                // 阶段三：详设 3.2.5 / 3.3.5 初始值
                0.6,
                10,
                true,
                true,
                true,
                true);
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
