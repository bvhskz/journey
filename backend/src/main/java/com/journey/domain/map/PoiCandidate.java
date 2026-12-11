package com.journey.domain.map;

/**
 * 高德 POI 检索/详情结果的内部投影（防腐层输出）。
 *
 * <p>只保留规则需要的字段：名称、城市归属（R1.1 / R1.2）、坐标与高德类型
 * （后续类别匹配）。城市字段允许为空——高德对直辖市等场景可能不返回 cityname，
 * 由调用方结合 provinceName 判定。
 */
public record PoiCandidate(
        String amapPoiId,
        String name,
        String provinceName,
        String cityName,
        String cityAdcode,
        Double lng,
        Double lat,
        String type,
        String typecode,
        String address
) {
}
