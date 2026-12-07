package com.journey.api.dto;

import java.time.LocalDateTime;

/**
 * 行程项投影，对应契约 {@code TripItemDto}。
 *
 * <p>契约中 {@code fixedBooking} / {@code mustVisit} 为 boolean，此处用 {@link Boolean}
 * 以兼容数据库 TINYINT(1) 可能为 null 的情况。
 */
public record TripItemDto(
        Long id,
        Integer orderNo,
        String amapPoiId,
        String poiName,
        Double lng,
        Double lat,
        Long categoryRuleId,
        Integer durationMin,
        String durationSource,
        String environment,
        String requestedStartTime,
        String earliestStartTime,
        String computedStartTime,
        String computedEndTime,
        Integer commuteMin,
        Integer bufferMin,
        Integer declaredCommuteMin,
        String transportMode,
        OpenPeriodSnapshotDto openPeriodSnapshot,
        String poiSource,
        LocalDateTime poiFetchedAt,
        Boolean fixedBooking,
        Boolean mustVisit,
        String rulesetVersion
) {
}