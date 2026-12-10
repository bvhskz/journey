package com.journey.domain.validation.engine;

/**
 * 类别匹配结果。
 *
 * <p>{@code matched=false} 表示未命中类别规则，引擎使用兜底时长并产生
 * {@code UNKNOWN_CATEGORY} 警告；{@code durationSource} 对应契约
 * {@code poi_category_rule@v1} / {@code fallback_rule}。
 */
public record ResolvedCategory(
        Long categoryRuleId,
        String ruleKey,
        int durationMin,
        String environment,
        String durationSource,
        boolean matched
) {

    public static final String SOURCE_CATEGORY_RULE = "poi_category_rule@v1";
    public static final String SOURCE_FALLBACK = "fallback_rule";
    public static final String ENVIRONMENT_UNKNOWN = "UNKNOWN";
}
