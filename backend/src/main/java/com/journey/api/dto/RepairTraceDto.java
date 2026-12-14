package com.journey.api.dto;

import com.journey.domain.enums.ActionCode;

import java.math.BigDecimal;

/**
 * 单轮修正动作轨迹，对应契约 {@code RepairTraceEntry}。
 *
 * <p>指标均为动作执行前后的值：fail 数、未封顶惩罚和与评分。未封顶惩罚和只用于
 * 字典序接受比较，不参与评分。
 */
public record RepairTraceDto(
        Integer iteration,
        ActionCode actionCode,
        ItemRefDto targetItem,
        Integer failCountBefore,
        Integer failCountAfter,
        BigDecimal weightedPenaltyBefore,
        BigDecimal weightedPenaltyAfter,
        Integer scoreBefore,
        Integer scoreAfter,
        Boolean accepted,
        String reason
) {
}
