package com.journey.application;

import com.journey.api.dto.PoiSearchResponse;
import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * POI 检索代理（阶段五 5.3，契约 v5.0.0 {@code GET /api/poi/search}）。
 *
 * <h2>必须复用现有链路</h2>
 * <p>注入的是被 {@code CachedMapDecorator} 装饰过的 {@link PoiSearchService}，
 * 因此<b>自动带缓存与 3QPS 出站限流</b>——绝不允许绕过直连高德。
 *
 * <h2>异常映射</h2>
 * <ul>
 *   <li>{@code RATE_LIMITED} → <b>42901</b></li>
 *   <li>其它（超时/配额/不可用）→ <b>50201</b></li>
 * </ul>
 *
 * <h2>Key 红线</h2>
 * <p>异常信息只带原因码，<b>不把原始 URL / Key</b> 透给调用方。
 *
 * <h2>分页 total 口径</h2>
 * <p>当前上游只返回单页候选，<b>没有真实总数</b>。这里按契约给出一个
 * <b>保守近似</b>：{@code total = (page-1)*size + items.size() + (满页 ? size : 0)}，
 * 即「满页就假定还有下一页」。该口径已写入交接说明，待 B 补 total 方法后替换。
 */
@Service
public class PoiSearchAppService {

    public static final int MAX_SIZE = 100;
    public static final int MAX_RADIUS = 50_000;
    public static final int MAX_KEYWORD = 100;
    public static final int MAX_CITY = 64;

    private final PoiSearchService poiSearchService;

    public PoiSearchAppService(PoiSearchService poiSearchService) {
        this.poiSearchService = poiSearchService;
    }

    /**
     * 检索 POI。
     *
     * @throws BizException 40001 参数非法；42901 限流；50201 上游失败
     */
    public PoiSearchResponse search(String keyword,
                                    Double centerLng, Double centerLat,
                                    Integer radius, Integer page, Integer size,
                                    String city, String types) {
        validate(keyword, centerLng, centerLat, radius, page, size, city);

        int p = page == null ? PoiSearchQuery.DEFAULT_PAGE : page;
        int s = size == null ? 20 : size;

        PoiSearchQuery query = new PoiSearchQuery(
                keyword.trim(),
                city == null || city.isBlank() ? null : city.trim(),
                parseTypes(types),
                (centerLng != null && centerLat != null) ? new MapPoint(centerLng, centerLat) : null,
                radius,
                p,
                s);

        List<PoiCandidate> found;
        try {
            found = poiSearchService.searchPoi(query);
        } catch (MapServiceException ex) {
            throw mapError(ex);
        }
        if (found == null) {
            found = List.of();
        }

        List<PoiSearchResponse.PoiSearchItem> items = found.stream()
                .map(c -> new PoiSearchResponse.PoiSearchItem(
                        c.amapPoiId(), c.name(), c.lng(), c.lat(),
                        c.cityName(), c.address(), c.type(), c.typecode()))
                .toList();

        long total = (long) (p - 1) * s + items.size() + (items.size() >= s ? s : 0);
        return new PoiSearchResponse(p, s, total, items);
    }

    // ------------------------------------------------------------ 校验与映射

    private static void validate(String keyword, Double centerLng, Double centerLat,
                                  Integer radius, Integer page, Integer size, String city) {
        if (keyword == null || keyword.isBlank()) {
            throw badRequest("keyword 必填");
        }
        if (keyword.length() > MAX_KEYWORD) {
            throw badRequest("keyword 长度不得超过 " + MAX_KEYWORD);
        }
        // centerLng/centerLat 必须成对出现
        if ((centerLng == null) != (centerLat == null)) {
            throw badRequest("centerLng 与 centerLat 必须成对出现");
        }
        if (radius != null && (radius < 1 || radius > MAX_RADIUS)) {
            throw badRequest("radius 必须在 1–" + MAX_RADIUS + " 之间");
        }
        if (page != null && page < 1) {
            throw badRequest("page 必须 ≥ 1");
        }
        if (size != null && (size < 1 || size > MAX_SIZE)) {
            throw badRequest("size 必须在 1–" + MAX_SIZE + " 之间");
        }
        if (city != null && city.length() > MAX_CITY) {
            throw badRequest("city 长度不得超过 " + MAX_CITY);
        }
    }

    private static List<String> parseTypes(String types) {
        if (types == null || types.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(types.split(","))
                .map(String::trim)
                .filter(t -> !t.isEmpty())
                .toList();
    }

    /** 领域异常 → 契约错误码：限流 42901，其余上游问题 50201。 */
    private static BizException mapError(MapServiceException ex) {
        UnknownReason reason = ex.reason();
        if (reason == UnknownReason.RATE_LIMITED) {
            return new BizException(ErrorCode.TOO_MANY_REQUESTS, "上游限流，请稍后重试");
        }
        return new BizException(ErrorCode.BAD_GATEWAY, "地图服务暂时不可用");
    }

    private static BizException badRequest(String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message);
    }
}