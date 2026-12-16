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
        boolean ruleR22Enabled,
        // ---- 阶段五 5.3：七组配置全外置，补齐剩余开关与上限 ----
        /** R3.1 开关（绕行检测）。 */
        boolean ruleR31Enabled,
        /** R3.2 开关（可达性）。 */
        boolean ruleR32Enabled,
        /** R4.1 开关（标签覆盖）。 */
        boolean ruleR41Enabled,
        /** R4.2 开关（人均预算）。 */
        boolean ruleR42Enabled,
        /** W1 开关（LLM 文案增强）。默认 false。 */
        boolean ruleW1Enabled,
        /** 单日项目上限。 */
        int maxItemsPerDay,
        /** 行程天数上限。 */
        int maxDays,
        /** 缺省每日开始时刻（HH:mm）。 */
        String defaultDayStart,
        /** R2.3 开关（开放时间窗）。默认 true。 */
        boolean ruleR23Enabled,
        /** R2.4 开关（单日总时长）。默认 true。 */
        boolean ruleR24Enabled
) {

    /** 兼容旧构造（阶段五 5.3 返修前调用方）：R2.3/R2.4 默认开启。 */
    public EngineConfig(
            int easyBudgetMinutes,
            int standardBudgetMinutes,
            int compactBudgetMinutes,
            int defaultBufferMin,
            int fallbackDurationMin,
            double detourThreshold,
            double coverageThreshold,
            String rulesetVersion,
            String ruleVersion,
            double similarityThreshold,
            int commuteDeviationThreshold,
            boolean ruleR11Enabled,
            boolean ruleR12Enabled,
            boolean ruleR21Enabled,
            boolean ruleR22Enabled,
            boolean ruleR31Enabled,
            boolean ruleR32Enabled,
            boolean ruleR41Enabled,
            boolean ruleR42Enabled,
            boolean ruleW1Enabled,
            int maxItemsPerDay,
            int maxDays,
            String defaultDayStart) {
        this(easyBudgetMinutes, standardBudgetMinutes, compactBudgetMinutes, defaultBufferMin,
                fallbackDurationMin, detourThreshold, coverageThreshold, rulesetVersion, ruleVersion,
                similarityThreshold, commuteDeviationThreshold, ruleR11Enabled, ruleR12Enabled,
                ruleR21Enabled, ruleR22Enabled, ruleR31Enabled, ruleR32Enabled, ruleR41Enabled,
                ruleR42Enabled, ruleW1Enabled, maxItemsPerDay, maxDays, defaultDayStart, true, true);
    }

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
                true,
                // ---- 阶段五 5.3 新增 ----
                true,   // ruleR31Enabled
                true,   // ruleR32Enabled
                true,   // ruleR41Enabled
                true,   // ruleR42Enabled
                false,  // ruleW1Enabled（W1 默认关闭）
                10,     // maxItemsPerDay
                7,      // maxDays
                "09:00",
                true,   // ruleR23Enabled
                true);  // ruleR24Enabled
    }

    /** 节奏对应的单日预算分钟；未知节奏按 STANDARD 处理。 */

    /**
     * 以默认值为基础做局部覆盖。
     *
     * <p>阶段五 5.3 把开关从 4 个扩到 9 个、并新增上限与调度字段后，
     * 直接调 15+ 参构造会非常脆弱。测试与调用方用 Builder 只写关心的字段，
     * <b>未指定的字段一律取 {@link #defaults()} 的值</b>，保证行为不变。
     */
    public static Builder builder() {
        return new Builder(defaults());
    }

    /** 局部覆盖构造器。 */
    public static final class Builder {
        private EngineConfig cfg;

        private Builder(EngineConfig base) {
            this.cfg = base;
        }

        public Builder similarityThreshold(double v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), cfg.coverageThreshold(), cfg.rulesetVersion(),
                    cfg.ruleVersion(), v, cfg.commuteDeviationThreshold(),
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    cfg.maxItemsPerDay(), cfg.maxDays(), cfg.defaultDayStart(),
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        public Builder commuteDeviationThreshold(int v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), cfg.coverageThreshold(), cfg.rulesetVersion(),
                    cfg.ruleVersion(), cfg.similarityThreshold(), v,
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    cfg.maxItemsPerDay(), cfg.maxDays(), cfg.defaultDayStart(),
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        public Builder ruleR11Enabled(boolean v) {
            return withSwitches(v, cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR12Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), v, cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR21Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), v,
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR22Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    v, cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR23Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), v, cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR24Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), v,
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR31Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    v, cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR32Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), v,
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR41Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    v, cfg.ruleR42Enabled(), cfg.ruleW1Enabled());
        }

        public Builder ruleR42Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), v, cfg.ruleW1Enabled());
        }

        public Builder ruleW1Enabled(boolean v) {
            return withSwitches(cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR23Enabled(), cfg.ruleR24Enabled(),
                    cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), v);
        }

        public Builder detourThreshold(double v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    v, cfg.coverageThreshold(), cfg.rulesetVersion(), cfg.ruleVersion(),
                    cfg.similarityThreshold(), cfg.commuteDeviationThreshold(),
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    cfg.maxItemsPerDay(), cfg.maxDays(), cfg.defaultDayStart(),
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        public Builder coverageThreshold(double v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), v, cfg.rulesetVersion(), cfg.ruleVersion(),
                    cfg.similarityThreshold(), cfg.commuteDeviationThreshold(),
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    cfg.maxItemsPerDay(), cfg.maxDays(), cfg.defaultDayStart(),
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        public Builder maxItemsPerDay(int v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), cfg.coverageThreshold(), cfg.rulesetVersion(),
                    cfg.ruleVersion(), cfg.similarityThreshold(), cfg.commuteDeviationThreshold(),
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    v, cfg.maxDays(), cfg.defaultDayStart(),
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        public Builder maxDays(int v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), cfg.coverageThreshold(), cfg.rulesetVersion(),
                    cfg.ruleVersion(), cfg.similarityThreshold(), cfg.commuteDeviationThreshold(),
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    cfg.maxItemsPerDay(), v, cfg.defaultDayStart(),
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        public Builder defaultDayStart(String v) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), cfg.coverageThreshold(), cfg.rulesetVersion(),
                    cfg.ruleVersion(), cfg.similarityThreshold(), cfg.commuteDeviationThreshold(),
                    cfg.ruleR11Enabled(), cfg.ruleR12Enabled(), cfg.ruleR21Enabled(),
                    cfg.ruleR22Enabled(), cfg.ruleR31Enabled(), cfg.ruleR32Enabled(),
                    cfg.ruleR41Enabled(), cfg.ruleR42Enabled(), cfg.ruleW1Enabled(),
                    cfg.maxItemsPerDay(), cfg.maxDays(), v,
                    cfg.ruleR23Enabled(), cfg.ruleR24Enabled());
            return this;
        }

        private Builder withSwitches(boolean r11, boolean r12, boolean r21, boolean r22,
                                     boolean r23, boolean r24,
                                     boolean r31, boolean r32, boolean r41, boolean r42,
                                     boolean w1) {
            cfg = new EngineConfig(cfg.easyBudgetMinutes(), cfg.standardBudgetMinutes(),
                    cfg.compactBudgetMinutes(), cfg.defaultBufferMin(), cfg.fallbackDurationMin(),
                    cfg.detourThreshold(), cfg.coverageThreshold(), cfg.rulesetVersion(),
                    cfg.ruleVersion(), cfg.similarityThreshold(), cfg.commuteDeviationThreshold(),
                    r11, r12, r21, r22, r31, r32, r41, r42, w1,
                    cfg.maxItemsPerDay(), cfg.maxDays(), cfg.defaultDayStart(),
                    r23, r24);
            return this;
        }

        public EngineConfig build() {
            return cfg;
        }
    }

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
