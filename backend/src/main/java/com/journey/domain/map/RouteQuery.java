package com.journey.domain.map;

/**
 * 路径规划条件。
 *
 * @param origin        起点坐标
 * @param destination   终点坐标
 * @param transportMode WALKING / DRIVING / TRANSIT；为空按 TRANSIT
 * @param city          城市名；TRANSIT 规划必需，其它方式可空
 */
public record RouteQuery(
        MapPoint origin,
        MapPoint destination,
        String transportMode,
        String city
) {

    public static final String DEFAULT_TRANSPORT_MODE = "TRANSIT";

    public RouteQuery {
        transportMode = (transportMode == null || transportMode.isBlank())
                ? DEFAULT_TRANSPORT_MODE
                : transportMode;
    }
}
