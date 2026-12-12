package com.journey.domain.validation.engine;

import com.journey.domain.enums.UnknownReason;
import com.journey.domain.validation.model.DayPlan;

import java.util.List;

/**
 * 单天调度结果。
 *
 * <p>{@code daySpanMin} 为最后一项 computedEnd 减 dayStartTime；空日或路径失败时为 null。
 * 组件和（通勤/游览/缓冲）与 {@code idleMin} 只进证据，不作为 R2.4 的判定值。
 *
 * <p>{@code pathFailureReason} 为本次调度首次路径失败的外部原因码；本地 fixture 缺 leg
 * 时为 null，规则以 {@code reason=PATH_FAILED} 表达。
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
        boolean pathFailed,
        UnknownReason pathFailureReason
) {

    public DaySchedule {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public boolean empty() {
        return items.isEmpty();
    }
}
