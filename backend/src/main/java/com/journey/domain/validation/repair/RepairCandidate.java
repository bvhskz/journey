package com.journey.domain.validation.repair;

import java.util.List;

/**
 * 替换候选项：来自 R1.1 Top3 或 B-4.6 候选库（{@code replacement_candidates.json}）。
 *
 * <p>{@code replaceable=false} 的候选不进入自动替换（如固定预约项）；
 * {@code preverified=true} 表示候选库已预筛通过 R1.1/R1.2，可在离线数据源下
 * 作为前置校验的兜底依据。
 */
public record RepairCandidate(
        String amapPoiId,
        String poiName,
        String city,
        String categoryRuleKey,
        String poiType,
        String poiTypecode,
        Double lng,
        Double lat,
        Integer durationMin,
        String environment,
        List<String> tags,
        boolean replaceable,
        boolean preverified
) {

    public RepairCandidate {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
