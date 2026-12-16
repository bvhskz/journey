package com.journey.api.dto;

import java.util.List;

/**
 * POI 检索响应（契约 v5.0.0 {@code PoiSearchResponse}）。
 *
 * <p>{@code data} 是分页对象；{@code items} 里每项必返 {@code amapPoiId/name/lng/lat}，
 * 其余字段可空。
 */
public record PoiSearchResponse(
        int page,
        int size,
        long total,
        List<PoiSearchItem> items) {

    /** 单条 POI。 */
    public record PoiSearchItem(
            String amapPoiId,
            String name,
            Double lng,
            Double lat,
            String city,
            String address,
            String type,
            String typecode) {
    }
}