package com.journey.domain.validation.engine;

import com.journey.domain.validation.model.DayPlan;

import java.util.List;

/**
 * 单天调度结果。
 *
 * <p>{@code daySpanMin} 为最后一项 computedEnd 减 dayStartTime；空日或路径失败时为 null。
 * 组件和（通勤/游览/缓冲）与 {@code idleMin} 只进证据，不作为 R2.4 的判定值。
 */
public record DaySchedule(
        DayPlan day,
        List<ItemSchedule> items,
        int commuteTotal,
        int durationTotal,
        int bufferTotal,
        Integer daySpanMin,
        int idleMin,
        boolean originMissing,
        boolean pathFailed
) {

    public DaySchedule {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public boolean empty() {
        return items.isEmpty();
    }
}
