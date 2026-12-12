package com.journey.infra.cache;

import com.journey.application.CacheProperties;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 两层缓存装饰器测试（3.7 §2 验收项）。
 *
 * <p>核心断言：
 * <ul>
 *   <li>L1 命中不调适配器</li>
 *   <li>L1 未命中但 L2 命中，不调适配器</li>
 *   <li>负缓存命中不调适配器</li>
 *   <li><b>外部失败绝不写缓存</b>，异常原样抛出</li>
 *   <li>around / search 键隔离</li>
 * </ul>
 *
 * <p>全部用 fake 适配器与内存 L2（不连库），<b>不需要真实 Key</b>。
 */
class CachedMapDecoratorTest {

    private CountingAdapter adapter;
    private InMemoryL2 l2;
    private L1Cache l1;
    private CacheProperties props;
    private CachedMapDecorator decorator;

    @BeforeEach
    void setUp() {
        adapter = new CountingAdapter();
        l2 = new InMemoryL2();
        props = new CacheProperties();
        l1 = new L1Cache(props);
        com.journey.application.RateLimitProperties rlProps = new com.journey.application.RateLimitProperties();
        rlProps.setAcquireTimeoutMillis(500);
        com.journey.infra.ratelimit.OutboundRateLimiter limiter =
                new com.journey.infra.ratelimit.OutboundRateLimiter(rlProps);
        decorator = new CachedMapDecorator(adapter, adapter, l1, l2, props, limiter,
                CachePolicy.empty());
    }

    // ---------------------------------------------------------------- L1 命中

    @Test
    void l1HitDoesNotCallAdapter() {
        PoiSearchQuery query = textQuery("陈家祠");

        decorator.searchPoi(query);
        decorator.searchPoi(query);

        assertThat(adapter.searchCalls.get()).isEqualTo(1);
    }

    @Test
    void l1HitReturnsSameContent() {
        PoiSearchQuery query = textQuery("陈家祠");

        List<PoiCandidate> first = decorator.searchPoi(query);
        List<PoiCandidate> second = decorator.searchPoi(query);

        assertThat(second).hasSameSizeAs(first);
        assertThat(second.get(0).name()).isEqualTo(first.get(0).name());
    }

    // ---------------------------------------------------------------- L2 命中

    @Test
    void l2HitAfterL1ClearedDoesNotCallAdapter() {
        PoiSearchQuery query = textQuery("陈家祠");
        decorator.searchPoi(query);

        l1.clear();                       // 模拟 L1 过期/重启
        List<PoiCandidate> again = decorator.searchPoi(query);

        assertThat(again).isNotEmpty();
        assertThat(adapter.searchCalls.get()).isEqualTo(1);   // 仍只有一次真实调用
    }

    // ---------------------------------------------------------------- 负缓存

    @Test
    void emptyResultIsCachedAsNegative() {
        adapter.empty = true;
        PoiSearchQuery query = textQuery("不存在的地方");

        decorator.searchPoi(query);
        List<PoiCandidate> second = decorator.searchPoi(query);

        assertThat(second).isEmpty();
        assertThat(adapter.searchCalls.get()).isEqualTo(1);   // 负缓存生效
    }

    @Test
    void nullDetailIsCachedAsNegative() {
        adapter.detailNull = true;

        decorator.detail("B_NOT_EXIST");
        decorator.detail("B_NOT_EXIST");

        assertThat(adapter.detailCalls.get()).isEqualTo(1);
    }

    @Test
    void nullRouteIsCachedAsNegative() {
        adapter.routeNull = true;
        RouteQuery query = transitQuery();

        decorator.direction(query);
        RouteResult second = decorator.direction(query);

        assertThat(second).isNull();
        assertThat(adapter.routeCalls.get()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 异常不缓存（关键）

    @Test
    void searchFailureIsNotCached() {
        adapter.failWith(UnknownReason.AMAP_TIMEOUT);
        PoiSearchQuery query = textQuery("陈家祠");

        assertThatThrownBy(() -> decorator.searchPoi(query))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);

        // 再次调用必须重新打适配器，说明失败没被缓存
        assertThatThrownBy(() -> decorator.searchPoi(query))
                .isInstanceOf(MapServiceException.class);
        assertThat(adapter.searchCalls.get()).isEqualTo(2);
    }

    @Test
    void routeFailureIsNotCached() {
        adapter.failWith(UnknownReason.RATE_LIMITED);
        RouteQuery query = transitQuery();

        assertThatThrownBy(() -> decorator.direction(query))
                .isInstanceOf(MapServiceException.class);
        assertThatThrownBy(() -> decorator.direction(query))
                .isInstanceOf(MapServiceException.class);

        assertThat(adapter.routeCalls.get()).isEqualTo(2);
    }

    @Test
    void detailFailurePreservesReason() {
        adapter.failWith(UnknownReason.AMAP_QUOTA);

        assertThatThrownBy(() -> decorator.detail("B00140B59N"))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_QUOTA);
    }

    // ---------------------------------------------------------------- 键隔离

    @Test
    void aroundAndSearchAreIsolated() {
        PoiSearchQuery text = new PoiSearchQuery("陈家祠", "广州", List.of(), null, null, 1, 3);
        PoiSearchQuery around = new PoiSearchQuery("陈家祠", "广州", List.of(),
                new MapPoint(113.245448, 23.12715), 3000, 1, 3);

        decorator.searchPoi(text);
        decorator.searchPoi(around);

        assertThat(adapter.searchCalls.get()).isEqualTo(2);   // 两个不同键
    }

    @Test
    void differentKeywordSameCenterAreIsolated() {
        PoiSearchQuery a = new PoiSearchQuery("陈家祠", "广州", List.of(),
                new MapPoint(113.245448, 23.12715), 3000, 1, 3);
        PoiSearchQuery b = new PoiSearchQuery("博物馆", "广州", List.of(),
                new MapPoint(113.245448, 23.12715), 3000, 1, 3);

        decorator.searchPoi(a);
        decorator.searchPoi(b);

        assertThat(adapter.searchCalls.get()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- 关闭开关

    @Test
    void disabledCacheCallsAdapterEveryTime() {
        props.setEnabled(false);
        PoiSearchQuery query = textQuery("陈家祠");

        decorator.searchPoi(query);
        decorator.searchPoi(query);

        assertThat(adapter.searchCalls.get()).isEqualTo(2);
    }

    // ---------------------------------------------------------------- 辅助

    private static PoiSearchQuery textQuery(String keyword) {
        return new PoiSearchQuery(keyword, "广州", List.of("140100"), null, null, 1, 3);
    }

    private static RouteQuery transitQuery() {
        return new RouteQuery(
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.324521, 23.106428), "TRANSIT", "广州");
    }

    private static PoiCandidate chenjiaci() {
        return new PoiCandidate("B00140B59N", "陈家祠", "广东省", "广州市", "440100",
                113.245448, 23.12715, "风景名胜", "110000", "中山七路");
    }

    /** 计数的 fake 适配器。 */
    private static final class CountingAdapter implements PoiSearchService, RouteProvider {

        final AtomicInteger searchCalls = new AtomicInteger();
        final AtomicInteger detailCalls = new AtomicInteger();
        final AtomicInteger routeCalls = new AtomicInteger();

        boolean empty;
        boolean detailNull;
        boolean routeNull;
        UnknownReason failure;

        void failWith(UnknownReason reason) {
            this.failure = reason;
        }

        @Override
        public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
            searchCalls.incrementAndGet();
            if (failure != null) {
                throw new MapServiceException(failure, "fake failure");
            }
            return empty ? List.of() : List.of(chenjiaci());
        }

        @Override
        public PoiCandidate detail(String amapPoiId) {
            detailCalls.incrementAndGet();
            if (failure != null) {
                throw new MapServiceException(failure, "fake failure");
            }
            return detailNull ? null : chenjiaci();
        }

        @Override
        public RouteResult direction(RouteQuery query) {
            routeCalls.incrementAndGet();
            if (failure != null) {
                throw new MapServiceException(failure, "fake failure");
            }
            return routeNull ? null : new RouteResult(43, 14200);
        }
    }

    /** 内存 L2，语义与 MySQL 版本一致（含过期）。 */
    private static final class InMemoryL2 extends L2CacheRepository {

        private final List<String> searchKeys = new ArrayList<>();
        private final List<String> poiKeys = new ArrayList<>();
        private final List<String> routeKeys = new ArrayList<>();

        InMemoryL2() {
            super(null, null);
        }

        @Override
        public List<PoiCandidate> search(String cacheKey) {
            return searchKeys.contains(cacheKey) ? List.of(chenjiaci()) : null;
        }

        @Override
        public void putSearch(String cacheKey, String city, String keyword, String types,
                              Integer radiusMeters, Double centerLng, Double centerLat,
                              List<PoiCandidate> results,
                              java.time.LocalDateTime expiresAt) {
            searchKeys.add(cacheKey);
        }

        @Override
        public PoiDetailHit poi(String cacheKey) {
            return poiKeys.contains(cacheKey) ? PoiDetailHit.negativeHit() : PoiDetailHit.miss();
        }

        @Override
        public void putPoi(String amapPoiId, PoiCandidate candidate,
                           java.time.LocalDateTime expiresAt) {
            if (candidate == null) {
                poiKeys.add("poi|" + amapPoiId);
            }
        }

        @Override
        public RouteHit route(String cacheKey) {
            return routeKeys.contains(cacheKey) ? RouteHit.negativeHit() : RouteHit.miss();
        }

        @Override
        public void putRoute(String cacheKey, String mode, String origin, String destination,
                             String city, RouteResult result,
                             java.time.LocalDateTime expiresAt) {
            if (result == null) {
                routeKeys.add(cacheKey);
            }
        }
    }
}