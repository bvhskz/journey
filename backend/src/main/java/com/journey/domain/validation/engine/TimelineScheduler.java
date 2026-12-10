package com.journey.domain.validation.engine;

/**
 * 时间轴推导（纯函数）。
 *
 * <p>公式（《详设工作底稿》§8）：
 * earliest = cursor + commute + buffer；
 * planned = max(earliest, requested)（requested 为空时 planned = earliest）；
 * end = planned + duration；下一项 cursor = end。
 */
public final class TimelineScheduler {

    public TimeSlot computeTimes(int cursorMin, int commuteMin, int bufferMin,
                                 Integer requestedStartMin, int durationMin) {
        int earliest = cursorMin + Math.max(0, commuteMin) + Math.max(0, bufferMin);
        int planned = requestedStartMin == null ? earliest : Math.max(earliest, requestedStartMin);
        int end = planned + Math.max(0, durationMin);
        return new TimeSlot(earliest, planned, end);
    }

    public record TimeSlot(int earliestStartMin, int plannedStartMin, int endMin) {
    }
}
