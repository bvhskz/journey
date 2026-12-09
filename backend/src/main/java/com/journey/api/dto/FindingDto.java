package com.journey.api.dto;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;

import java.util.Map;

/**
 * 单条校验发现，对应契约 {@code Finding}。
 *
 * <p>{@code evidence} 保存规则判定证据 facts，键随规则而定；trip 级规则（如 R4.1）的
 * {@code itemRef} 为空。unknown / NA 的 {@code penalty} 为 0，且不参与扣分与 pass 统计。
 */
public record FindingDto(
        ItemRefDto itemRef,
        RuleCode ruleCode,
        String ruleVersion,
        FindingLevel level,
        Map<String, Object> evidence,
        String suggestion,
        Integer penalty,
        Boolean capped,
        String durationSource
) {
}
