package com.journey.domain.validation.model;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * 单天输入：天序号、日期、当天起始时刻与按序排列的行程项。
 */
public record DayPlan(
        Integer dayNo,
        LocalDate date,
        LocalTime dayStartTime,
        List<PlanItem> items
) {

    public DayPlan {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
