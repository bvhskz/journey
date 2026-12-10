package com.journey.domain.validation.engine;

import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.rule.R2Rule;
import com.journey.domain.validation.rule.R3Rule;
import com.journey.domain.validation.rule.R4Rule;

import java.util.ArrayList;
import java.util.List;

/**
 * 阶段二本地规则引擎入口。
 *
 * <p>执行顺序：类别匹配与调度（DATA）→ R2.3 / R2.4 → R3.1 / R3.2 → R4.1 / R4.2。
 * 输出顺序稳定（按天、按项、按规则固定顺序），同一输入重复执行得到完全一致的结果。
 *
 * <p>应用层在 2.7 接入时：解析 input_snapshot → {@link TripInput}，
 * 调用 {@link #validate(TripInput, RuleDataProvider)}，再把领域 {@link Finding}
 * 映射为契约 {@code FindingDto}。
 */
public final class ValidationEngine {

    private final EngineConfig config;

    public ValidationEngine() {
        this(EngineConfig.defaults());
    }

    public ValidationEngine(EngineConfig config) {
        this.config = config == null ? EngineConfig.defaults() : config;
    }

    public ValidationResult validate(TripInput trip, RuleDataProvider data) {
        ScheduleResult schedule = new ScheduleEngine(config, data).schedule(trip);

        List<Finding> findings = new ArrayList<>(schedule.auxiliaryFindings());
        findings.addAll(new R2Rule(config).validate(trip, schedule, data));
        findings.addAll(new R3Rule(config).validate(schedule));
        findings.addAll(new R4Rule(config).validate(trip, schedule, data));

        return new ValidationResult(findings, schedule);
    }

    public EngineConfig config() {
        return config;
    }
}
