package com.journey.domain.validation.data;

import java.time.LocalTime;

/**
 * 单个开放段；{@code lastEntryTime} 为空时按 {@code closeTime} 处理。
 */
public record OpenSegment(
        LocalTime openTime,
        LocalTime closeTime,
        LocalTime lastEntryTime
) {

    public LocalTime effectiveLastEntry() {
        return lastEntryTime == null ? closeTime : lastEntryTime;
    }
}
