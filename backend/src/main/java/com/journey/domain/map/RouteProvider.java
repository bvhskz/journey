package com.journey.domain.map;

/**
 * 路径规划领域接口（R2.1 / R2.2 / 时间轴的真实通勤来源）。
 *
 * <p>实现方为高德适配器（B 的 3.6），缓存与限流由应用层装饰（D 的 3.7）。
 * 失败与 POI 检索同口径：抛 {@link MapServiceException}，规则记 unknown 并带原因码。
 */
public interface RouteProvider {

    /**
     * 规划一段路径。
     *
     * @throws MapServiceException 外部调用失败
     */
    RouteResult direction(RouteQuery query);
}
