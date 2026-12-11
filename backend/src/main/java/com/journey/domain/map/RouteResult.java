package com.journey.domain.map;

/**
 * 路径规划结果。
 *
 * @param durationMin    通勤时长（分钟），由适配器按秒向上取整
 * @param distanceMeters 路径距离（米）
 */
public record RouteResult(
        int durationMin,
        int distanceMeters
) {
}
