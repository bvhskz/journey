package com.journey.domain.validation.engine;

import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.rule.R1Rule;
import com.journey.domain.validation.rule.R2Rule;
import com.journey.domain.validation.rule.R3Rule;
import com.journey.domain.validation.rule.R4Rule;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则引擎入口。
 *
 * <p>执行顺序：类别匹配与调度 → R1.1/R1.2（联网 POI 检索）→ R2.1–R2.4 → R3.1/R3.2 → R4.1/R4.2。
 * 输出顺序稳定（按天、按项、按规则固定顺序），同一输入重复执行得到完全一致的结果。
 *
 * <p>R1.1/R1.2/R2.1/R2.2 仅在 {@link RuleDataProvider#supportsNetworkRules()} 为 true
 * 或 provider 返回支持的 POI 检索结果时产出；阶段二本地夹具保持原有输出。
 *
 * <p><b>阶段三 3.7 拆分</b>：为让 NETWORK 阶段在真实外部调用期间可被轮询看到，
 * 把原先一体的 {@code validate} 拆成两段：
 * <ol>
 *   <li>{@link #schedule} —— 类别匹配 + 时间轴推导。联网 provider 下<b>通勤路径规划在此发生</b>。</li>
 *   <li>{@link #evaluate} —— 规则判定。联网 provider 下 <b>R1.1/R1.2 的 POI 检索在此发生</b>。</li>
 * </ol>
 * 编排器在两者<b>之间</b>推进到 NETWORK(75)，从而覆盖全部外部调用期间。
 * 原有的 {@link #validate} 保留为「两段连跑」的便捷入口，行为与拆分前一致。
 */
public final class ValidationEngine {

    private final EngineConfig config;

    public ValidationEngine() {
        this(EngineConfig.defaults());
    }

    public ValidationEngine(EngineConfig config) {
        this.config = config == null ? EngineConfig.defaults() : config;
    }

    /**
     * 两段连跑（兼容入口）：先调度再判定。
     *
     * <p>行为与 3.7 之前完全一致；需要观测 NETWORK 阶段的调用方请改用
     * {@link #schedule} + {@link #evaluate}。
     */
    public ValidationResult validate(TripInput trip, RuleDataProvider data) {
        ScheduleResult schedule = schedule(trip, data);
        List<Finding> findings = evaluate(trip, schedule, data);
        return new ValidationResult(findings, schedule);
    }

    /**
     * 第一阶段：类别匹配与时间轴推导。
     *
     * <p>联网 provider 的通勤路径规划发生在本阶段；调用方应在返回<b>之后</b>、
     * 进入 {@link #evaluate} <b>之前</b>推进 NETWORK 阶段。
     */
    public ScheduleResult schedule(TripInput trip, RuleDataProvider data) {
        return new ScheduleEngine(config, data).schedule(trip);
    }

    /**
     * 第二阶段：六条本地规则 + 联网规则判定。
     *
     * <p>联网 provider 的 POI 检索（R1.1/R1.2）发生在本阶段。
     *
     * @return 稳定顺序的发现列表（不含调度产生的 auxiliaryFindings，需调用方合并）
     */
    public List<Finding> evaluate(TripInput trip, ScheduleResult schedule, RuleDataProvider data) {
        List<Finding> findings = new ArrayList<>(schedule.auxiliaryFindings());
        findings.addAll(new R1Rule(config).validate(trip, data));
        findings.addAll(new R2Rule(config).validate(trip, schedule, data));

        // 阶段五 5.3：R3/R4 的开关在这里门控（评审 PR #48 阻塞项 2）。
        // 关闭后整条规则不执行、不产出任何 finding，而不是「执行了但不计入」——
        // 后者仍会在报告里留下痕迹，与「关闭即不产出」的语义不符。
        if (config.ruleR31Enabled() || config.ruleR32Enabled()) {
            findings.addAll(new R3Rule(config).validate(schedule));
        }
        if (config.ruleR41Enabled() || config.ruleR42Enabled()) {
            findings.addAll(new R4Rule(config).validate(trip, schedule, data));
        }
        return findings;
    }

    public EngineConfig config() {
        return config;
    }
}
