package com.journey.domain.validation.data;

import java.util.List;

/**
 * 某 POI 在某天的开放信息。
 *
 * <p>{@code closed=true} 表示闭馆日；{@code segments} 为当天全部开放段，
 * R2.3 要求整段游览落在<b>同一个</b>开放段内，禁止跨午休拼段。
 * {@code closed=false} 且 {@code segments} 为空视为缺数据（unknown）。
 */
public record OpenPeriodInfo(
        boolean closed,
        List<OpenSegment> segments,
        String source
) {

    public OpenPeriodInfo {
        segments = segments == null ? List.of() : List.copyOf(segments);
    }

    public static OpenPeriodInfo closedDay(String source) {
        return new OpenPeriodInfo(true, List.of(), source);
    }
}
