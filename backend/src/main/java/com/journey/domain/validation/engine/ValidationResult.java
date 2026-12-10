package com.journey.domain.validation.engine;

import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.model.Finding;

import java.util.List;

/**
 * 一次校验的领域结果：全部发现 + 调度明细（供后续写 trip_item 快照或前端时间轴使用）。
 */
public record ValidationResult(
        List<Finding> findings,
        ScheduleResult schedule
) {

    public ValidationResult {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    public List<Finding> findingsOf(RuleCode ruleCode) {
        return findings.stream().filter(f -> f.ruleCode() == ruleCode).toList();
    }
}
