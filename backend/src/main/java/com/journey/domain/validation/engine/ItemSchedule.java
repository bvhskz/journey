package com.journey.domain.validation.engine;

import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.util.TimeUtil;

/**
 * 单个行程项的调度结果。
 *
 * <p>时刻均以「零点起的分钟数」保存：{@code earliestStartMin} 为最早可行开始，
 * {@code plannedStartMin} 为结合用户请求时刻后的计划开始，{@code endMin} 为计划结束。
 * 任一段路径失败后，该项及后续项的上述字段全部为 null。
 */
public record ItemSchedule(
        PlanItem item,
        ResolvedCategory category,
        Integer commuteMin,
        Integer earliestStartMin,
        Integer plannedStartMin,
        Integer endMin,
        boolean pathFailed,
        int bufferMin
) {

    public boolean scheduled() {
        return endMin != null;
    }

    public String earliestStartText() {
        return earliestStartMin == null ? null : TimeUtil.formatHm(earliestStartMin);
    }

    public String plannedStartText() {
        return plannedStartMin == null ? null : TimeUtil.formatHm(plannedStartMin);
    }

    public String endText() {
        return endMin == null ? null : TimeUtil.formatHm(endMin);
    }
}
