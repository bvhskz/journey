package com.journey.api.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 行程投影，对应契约 {@code TripDto}。字段名不得改动（前端类型由此生成）。
 */
public record TripDto(
        Long id,
        String destinationCity,
        LocalDate startDate,
        Integer days,
        String pace,
        Integer budgetMin,
        Integer budgetMax,
        List<String> tags,
        OriginDto origin,
        String transportMode,
        String status,
        LocalDateTime createdAt,
        List<TripDayDto> dayPlans
) {
}