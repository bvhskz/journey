package com.journey.domain.map;

import java.util.List;

/**
 * POI 检索条件，对应详设 3.2.5「城市 + 关键词 + 类型 + 半径 + 中心点」。
 *
 * @param keyword      名称或关键词，不能为空
 * @param city         城市过滤；为空表示全国检索（R1.2 需要跨城市候选）
 * @param types        高德类型码，可空；多个类型按 OR 检索
 * @param center       检索中心点，可空；与 radiusMeters 同时给出时按周边检索
 * @param radiusMeters 周边检索半径（米），可空
 * @param page         页码，为空默认 1
 * @param limit        期望返回条数，为空默认 3（R1.1 的 Top3 证据）
 */
public record PoiSearchQuery(
        String keyword,
        String city,
        List<String> types,
        MapPoint center,
        Integer radiusMeters,
        Integer page,
        Integer limit
) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_LIMIT = 3;

    public PoiSearchQuery {
        types = types == null ? List.of() : List.copyOf(types);
        page = page == null ? DEFAULT_PAGE : page;
        limit = limit == null ? DEFAULT_LIMIT : limit;
    }
}
