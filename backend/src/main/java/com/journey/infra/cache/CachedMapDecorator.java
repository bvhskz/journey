package com.journey.infra.cache;

import com.journey.application.CacheProperties;
import com.journey.domain.map.CacheKey;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 两层缓存的 {@link PoiSearchService} / {@link RouteProvider} 装饰器（3.7 §2）。
 *
 * <p>调用链：{@code 装饰器 → L1 → L2 → AmapMapAdapter}。
 *
 * <p><b>三态语义（关键）</b>：
 * <ul>
 *   <li><b>未命中</b>（L1/L2 都没有）→ 调适配器，成功后写入 L1 + L2</li>
 *   <li><b>负缓存命中</b>（空列表 / detail=null / direction=null）→ 直接返回空结果，
 *       <b>不调适配器</b>，TTL 30min</li>
 *   <li><b>外部失败</b>（{@link MapServiceException}）→ <b>原样抛出，绝不写缓存</b>，
 *       避免把超时/配额/限流这类临时故障固化</li>
 * </ul>
 *
 * <p><b>不改变规则口径</b>：空结果仍是「无候选」，不冒充 unknown；这是 3.5 的约定。
 */
@Component
@Primary
public class CachedMapDecorator implements PoiSearchService, RouteProvider {

    private static final Logger log = LoggerFactory.getLogger(CachedMapDecorator.class);

    private final PoiSearchService delegateSearch;
    private final RouteProvider delegateRoute;
    private final L1Cache l1;
    private final L2CacheRepository l2;
    private final CacheProperties properties;
    /** 缓存策略（读 cache_policy.json，L2 TTL 按前缀/mode 区分）。 */
    private final CachePolicy cachePolicy;
    private final com.journey.infra.ratelimit.OutboundRateLimiter rateLimiter;

    public CachedMapDecorator(
            @Qualifier("amapMapAdapter") PoiSearchService delegateSearch,
            @Qualifier("amapMapAdapter") RouteProvider delegateRoute,
                              L1Cache l1,
                              L2CacheRepository l2,
                              CacheProperties properties,
                              com.journey.infra.ratelimit.OutboundRateLimiter rateLimiter,
                              CachePolicy cachePolicy) {
        this.delegateSearch = delegateSearch;
        this.delegateRoute = delegateRoute;
        this.l1 = l1;
        this.l2 = l2;
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.cachePolicy = cachePolicy;
    }

    /** 委托底层适配器的凭据可用性（供 datasourceVersions 判定 amap@live）。 */
    @Override
    public boolean available() {
        return delegateSearch.available();
    }

    // ---------------------------------------------------------------- POI 检索

    @Override
    public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
        String key = CacheKey.of(query);
        if (!properties.isEnabled()) {
            return delegateSearch.searchPoi(query);
        }

        // L1
        List<PoiCandidate> fromL1 = l1.getSearch(key);
        if (fromL1 != null) {
            return fromL1;
        }
        // L2
        List<PoiCandidate> fromL2 = l2.search(key);
        if (fromL2 != null) {
            l1.putSearch(key, fromL2);
            return fromL2;
        }

        // 未命中 → 先取限流令牌，再调适配器；异常原样抛出，不缓存
        rateLimiter.acquirePoi();
        List<PoiCandidate> fresh = delegateSearch.searchPoi(query);

        boolean negative = fresh == null || fresh.isEmpty();
        String prefix = CacheKey.prefixOf(key);
        LocalDateTime expiresAt = l2ExpiresAt(prefix, null, negative);
        l1.putSearch(key, fresh);
        l2.putSearch(key,
                query.city(),
                query.keyword(),
                CacheKey.typesCsv(query.types()),
                query.radiusMeters(),
                query.center() == null ? null : query.center().lng(),
                query.center() == null ? null : query.center().lat(),
                fresh,
                expiresAt);
        log.debug("Search miss -> fetched {} candidates, negative={}", fresh.size(), negative);
        return fresh;
    }

    @Override
    public PoiCandidate detail(String amapPoiId) {
        String key = CacheKey.poi(amapPoiId);
        if (!properties.isEnabled()) {
            return delegateSearch.detail(amapPoiId);
        }

        L1Cache.DetailHit hit1 = l1.getPoi(key);
        if (hit1.found()) {
            return hit1.candidate();
        }
        // poi_cache 主键是 amap_poi_id，这里传原始 ID（L1 仍用带前缀的 key 避免与其它类型冲突）
        L2CacheRepository.PoiDetailHit hit2 = l2.poi(amapPoiId);
        if (hit2.found()) {
            l1.putPoi(key, hit2.candidate());
            return hit2.candidate();
        }

        rateLimiter.acquirePoi();
        PoiCandidate fresh;
        try {
            fresh = delegateSearch.detail(amapPoiId);
        } catch (IllegalArgumentException ex) {
            // 参数非法（如 ID 为空）：不缓存，转成外部失败让规则记 unknown，
            // 避免把单个坏项冒泡成整任务 FAILED
            throw new MapServiceException(com.journey.domain.enums.UnknownReason.AMAP_TIMEOUT,
                    "POI detail 参数非法: " + ex.getMessage(), ex);
        }
        l1.putPoi(key, fresh);
        l2.putPoi(amapPoiId, fresh, l2ExpiresAt(CacheKey.POI, null, fresh == null));
        return fresh;
    }

    // ---------------------------------------------------------------- 路径

    @Override
    public RouteResult direction(RouteQuery query) {
        String key = CacheKey.route(query);
        if (!properties.isEnabled()) {
            return delegateRoute.direction(query);
        }

        L1Cache.RouteHit hit1 = l1.getRoute(key);
        if (hit1.found()) {
            return hit1.result();
        }
        L2CacheRepository.RouteHit hit2 = l2.route(key);
        if (hit2.found()) {
            l1.putRoute(key, hit2.result());
            return hit2.result();
        }

        rateLimiter.acquireRoute();
        RouteResult fresh;
        try {
            fresh = delegateRoute.direction(query);
        } catch (IllegalArgumentException ex) {
            // TRANSIT 缺城市等参数问题：同样降级为 unknown，不让任务整体失败
            throw new MapServiceException(com.journey.domain.enums.UnknownReason.AMAP_TIMEOUT,
                    "路径规划参数非法: " + ex.getMessage(), ex);
        }
        l1.putRoute(key, fresh);
        l2.putRoute(key,
                query.transportMode(),
                CacheKey.routeOrigin(query.origin()),
                CacheKey.routeDestination(query.destination()),
                query.city(),
                fresh,
                l2ExpiresAt(CacheKey.ROUTE, query.transportMode(), fresh == null));
        return fresh;
    }

    // ---------------------------------------------------------------- 内部

    /**
     * L2 过期时间。
     *
     * <p>负缓存统一 {@code negative_cache_minutes}（默认 30min）；
     * 正缓存按 {@code cache_policy.json} 的 <b>per-prefix L2 TTL</b>：
     * search/around/poi 24h，route WALKING/DRIVING 12h、TRANSIT 6h。
     */
    private LocalDateTime l2ExpiresAt(String prefix, String mode, boolean negative) {
        Duration ttl = negative
                ? cachePolicy.negativeTtl()
                : cachePolicy.l2Ttl(prefix, mode);
        return LocalDateTime.now().plus(ttl);
    }
}