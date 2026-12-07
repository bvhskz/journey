package com.journey.api.dto;

import java.time.LocalDateTime;

/**
 * 开放时段快照，对应契约 {@code OpenPeriodSnapshot}。
 */
public record OpenPeriodSnapshotDto(
        String openTime,
        String closeTime,
        String lastEntryTime,
        Boolean closed,
        String source,
        LocalDateTime knowledgeUpdatedAt
) {
}