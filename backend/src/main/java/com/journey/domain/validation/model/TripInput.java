package com.journey.domain.validation.model;

import java.util.List;

/**
 * 校验入口输入模型（TripInput）：行程级字段 + 按天分组的行程项。
 *
 * <p>由应用层从 {@code input_snapshot} 解析组装；规则引擎只读本模型，
 * 不直接访问数据库、缓存或知识库。
 */
public record TripInput(
        Long tripId,
        String destinationCity,
        String pace,
        Integer budgetMin,
        Integer budgetMax,
        List<String> tags,
        Origin origin,
        String transportMode,
        List<DayPlan> days
) {

    public TripInput {
        tags = tags == null ? List.of() : List.copyOf(tags);
        days = days == null ? List.of() : List.copyOf(days);
    }
}
