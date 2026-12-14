package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.validation.model.ItemRef;

/**
 * 单轮修正动作轨迹（领域模型），对应契约 {@code RepairTraceEntry} 与
 * {@code repair_trace} 表。
 *
 * <p>{@code targetItem} / {@code targetItemId} 记录动作执行前的目标项坐标；
 * {@code stateHash} 记录动作尝试后的候选状态哈希（降级建议为当前状态哈希），
 * 仅用于护栏与落库，不暴露到报告契约。
 */
public record RepairTrace(
        int iteration,
        ActionCode actionCode,
        ItemRef targetItem,
        Long targetItemId,
        int failCountBefore,
        int failCountAfter,
        int weightedPenaltyBefore,
        int weightedPenaltyAfter,
        int scoreBefore,
        int scoreAfter,
        boolean accepted,
        String reason,
        String stateHash
) {
}
