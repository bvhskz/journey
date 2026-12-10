package com.journey.domain.validation.data;

import java.time.LocalDate;

/**
 * 闭馆日记录（来自 {@code poi_knowledge.closed_dates}）。
 */
public record ClosedDate(
        LocalDate date,
        String reason
) {
}
