package com.journey.domain.map;

import java.util.List;

/**
 * POI 检索领域接口（阶段三联网规则的数据来源）。
 *
 * <p>实现方为高德适配器（B 的 3.6），缓存与限流由应用层装饰（D 的 3.7）；
 * 规则引擎与单测只依赖本接口，可用固定 stub 复现。
 *
 * <p>失败口径：外部不可用（超时、配额、限流）统一抛 {@link MapServiceException}，
 * 由规则转为 unknown 并带 {@code unknownReason}；<b>不要返回空列表冒充失败</b>。
 */
public interface PoiSearchService {

    /**
     * 外部凭据是否已配置（例如 AMAP_KEY 存在）。
     *
     * <p>默认 {@code true}；装饰器应委托给被包装的适配器，
     * 供 {@code datasourceVersions} 区分 {@code amap@live} 与 {@code amap@unavailable}。
     */
    default boolean available() {
        return true;
    }

    /**
     * 按名称/关键词检索 POI。
     *
     * @return 候选列表；无匹配返回空列表，不返回 null
     * @throws MapServiceException 外部调用失败
     */
    List<PoiCandidate> searchPoi(PoiSearchQuery query);

    /**
     * 按高德 POI ID 取详情。
     *
     * @return 详情；POI 不存在返回 null
     * @throws MapServiceException 外部调用失败
     */
    PoiCandidate detail(String amapPoiId);
}
