package com.journey.api.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 行程投影，对应契约 {@code TripDto}。字段名不得改动（前端类型由此生成）。
 *
 * <p>{@code createdAt} 用 {@link OffsetDateTime}：契约类型为 {@code date-time}，
 * 概要设计要求 ISO 8601 带时区偏移，LocalDateTime 会输出无偏移的裸时间。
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
        OffsetDateTime createdAt,
        List<TripDayDto> dayPlans
) {
}