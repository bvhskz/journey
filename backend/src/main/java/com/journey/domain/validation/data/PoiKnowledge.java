package com.journey.domain.validation.data;

import java.util.List;

/**
 * POI 人工知识（对应 {@code poi_knowledge}）：类别键、时长/环境覆盖、闭馆日与价格。
 *
 * <p>类别键用于优先匹配 {@link CategoryRule#ruleKey()}；时长/环境覆盖优先于类别规则默认值。
 */
public record PoiKnowledge(
        String amapPoiId,
        String name,
        String categoryRuleKey,
        Integer durationOverrideMin,
        String environmentOverride,
        List<ClosedDate> closedDates,
        PriceRange price
) {

    public PoiKnowledge {
        closedDates = closedDates == null ? List.of() : List.copyOf(closedDates);
    }
}
