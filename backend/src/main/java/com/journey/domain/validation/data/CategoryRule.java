package com.journey.domain.validation.data;

/**
 * 类别规则（对应 {@code poi_category_rule} 的一行）。
 *
 * <p>{@code amapTypePattern} 以 {@code |} 分隔：纯数字项按 typecode 前缀匹配，
 * 文本项按高德 type 路径包含匹配；空模式视为兜底规则、不参与命中。
 */
public record CategoryRule(
        Long id,
        String ruleKey,
        String amapTypePattern,
        Integer durationMin,
        String environment,
        Integer priority,
        Integer fallbackDurationMin
) {
}
