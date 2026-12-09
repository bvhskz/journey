package com.journey.api.dto;

/**
 * 行程项引用，对应契约 {@code ItemRef}。
 */
public record ItemRefDto(
        Integer dayNo,
        Integer orderNo
) {
}
