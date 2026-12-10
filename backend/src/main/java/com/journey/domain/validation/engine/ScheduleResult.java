package com.journey.domain.validation.engine;

import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;

import java.util.List;

/**
 * 调度阶段的完整产物：逐天调度结果 + 类别未命中等辅助发现。
 */
public record ScheduleResult(
        TripInput trip,
        List<DaySchedule> days,
        List<Finding> auxiliaryFindings
) {

    public ScheduleResult {
        days = days == null ? List.of() : List.copyOf(days);
        auxiliaryFindings = auxiliaryFindings == null ? List.of() : List.copyOf(auxiliaryFindings);
    }
}
