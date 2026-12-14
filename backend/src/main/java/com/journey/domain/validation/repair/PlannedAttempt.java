package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.TripInput;

import java.util.List;

/**
 * 规划器给出的一次动作尝试。
 *
 * <p>{@code executable=false} 表示前置条件不满足，降级为建议（不改变状态，
 * 仅以 accepted=false 写入轨迹）；{@code executable=true} 携带动作执行并增量重校验后的
 * 新行程与新 findings，交引擎做字典序接受/回滚判定。
 */
public record PlannedAttempt(
        ActionCode actionCode,
        ItemRef targetItem,
        Long targetItemId,
        String signature,
        boolean executable,
        String reason,
        TripInput newTrip,
        List<Finding> newFindings
) {

    public PlannedAttempt {
        newFindings = newFindings == null ? null : List.copyOf(newFindings);
    }

    public static PlannedAttempt suggestion(ActionCode actionCode, ItemRef targetItem,
                                            Long targetItemId, String signature, String reason) {
        return new PlannedAttempt(actionCode, targetItem, targetItemId, signature,
                false, reason, null, null);
    }

    public static PlannedAttempt executable(ActionCode actionCode, ItemRef targetItem,
                                            Long targetItemId, String signature, String reason,
                                            TripInput newTrip, List<Finding> newFindings) {
        return new PlannedAttempt(actionCode, targetItem, targetItemId, signature,
                true, reason, newTrip, newFindings);
    }
}
