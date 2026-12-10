package com.journey.domain.validation.model;

import java.time.LocalTime;
import java.util.List;

/**
 * 单个行程项输入。
 *
 * <p>{@code categoryRuleKey} / {@code poiType} / {@code poiTypecode} 用于类别匹配：
 * 知识库给出类别键时优先按键匹配，否则按高德 type/typecode 匹配。
 * {@code durationMin} / {@code environment} 为已解析快照值，类别匹配未命中时兜底使用。
 */
public record PlanItem(
        Long itemId,
        Integer orderNo,
        String amapPoiId,
        String poiName,
        Double lng,
        Double lat,
        String categoryRuleKey,
        String poiType,
        String poiTypecode,
        Integer durationMin,
        String durationSource,
        String environment,
        LocalTime requestedStartTime,        Integer declaredCommuteMin,
        Integer bufferMin,
        String transportMode,
        Boolean fixedBooking,
        Boolean mustVisit,
        List<String> tags
) {

    public PlanItem {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
