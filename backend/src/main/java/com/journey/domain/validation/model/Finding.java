package com.journey.domain.validation.model;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;

import java.util.Map;

/**
 * 领域层校验发现，与契约 {@code Finding} 字段一致；API 层负责映射为 {@code FindingDto}。
 *
 * <p>{@code penalty} 为单次原始扣分（未封顶），{@code capped} 在评分阶段（阶段四）才置位。
 */
public record Finding(
        ItemRef itemRef,
        RuleCode ruleCode,
        String ruleVersion,
        FindingLevel level,
        Map<String, Object> evidence,
        String suggestion,
        int penalty,
        boolean capped,
        String durationSource
) {
}
