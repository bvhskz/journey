package com.journey.api.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * 行程分天投影，对应契约 {@code TripDayDto}。
 */
public record TripDayDto(
        Long id,
        LocalDate date,
        String dayStartTime,
        Integer orderNo,
        List<TripItemDto> items
) {
}