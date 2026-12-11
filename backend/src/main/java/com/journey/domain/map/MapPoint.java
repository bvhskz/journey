package com.journey.domain.map;

/**
 * 地图坐标点。
 *
 * <p>POI 检索的中心点与路径规划的起终点共用本类型；坐标缺失时由调用方决定
 * 记 unknown 还是先做 POI 解析，均不得以 0,0 兜底。
 */
public record MapPoint(
        Double lng,
        Double lat
) {
}
