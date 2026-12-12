package com.journey.infra.cache;

import com.journey.application.CacheProperties;
import com.journey.application.RateLimitProperties;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import com.journey.infra.ratelimit.OutboundRateLimiter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 缓存策略测试（评审 P1-1 验收项）。
 *
 * <p>断言 {@code cache_policy.json} 被正确读取，且 L2 TTL 按<b>前缀 / 交通方式</b>区分：
 * search/around/poi = 24h，route WALKING/DRIVING = 12h、TRANSIT = 6h，负缓存 30min。
 */
class CachePolicyTest {

    private final CachePolicy policy = CachePolicy.load(new ObjectMapper());

    @Test
    void searchAroundPoiUse24Hours() {
        assertThat(policy.l2Ttl("search", null)).isEqualTo(Duration.ofHours(24));
        assertThat(policy.l2Ttl("around", null)).isEqualTo(Duration.ofHours(24));
        assertThat(policy.l2Ttl("poi", null)).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void routeUsesModeSpecificTtl() {
        assertThat(policy.l2Ttl("route", "WALKING")).isEqualTo(Duration.ofHours(12));
        assertThat(policy.l2Ttl("route", "DRIVING")).isEqualTo(Duration.ofHours(12));
        assertThat(policy.l2Ttl("route", "TRANSIT")).isEqualTo(Duration.ofHours(6));
    }

    @Test
    void routeModeIsCaseInsensitive() {
        assertThat(policy.l2Ttl("route", "transit")).isEqualTo(Duration.ofHours(6));
    }

    @Test
    void negativeTtlIs30Minutes() {
        assertThat(policy.negativeTtl()).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void l1TtlDiffersFromL2() {
        // L1 是分钟级（热缓存），L2 是小时级（共享缓存）
        assertThat(policy.l1Ttl("poi", null)).isEqualTo(Duration.ofMinutes(60));
        assertThat(policy.l2Ttl("poi", null)).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void unknownPrefixFallsBackToConservativeDefault() {
        assertThat(policy.l2Ttl("weather", null)).isEqualTo(Duration.ofHours(1));
        assertThat(policy.l2Ttl("nope", null)).isEqualTo(Duration.ofHours(6));
    }

    // ---------------------------------------------------------------- 装饰器实际写入的 TTL

    /** 捕获 L2 写入的 expiresAt，验证装饰器没有再用 L1 的 60 分钟。 */
    @Test
    void decoratorWritesPerPrefixExpiryIntoL2() {
        CapturingL2 l2 = new CapturingL2();
        CacheProperties props = new CacheProperties();
        RateLimitProperties rl = new RateLimitProperties();
        rl.setAcquireTimeoutMillis(1000);
        FakeMap map = new FakeMap();
        CachedMapDecorator decorator = new CachedMapDecorator(
                map, map, new L1Cache(props), l2, props,
                new OutboundRateLimiter(rl), policy);

        // 说明：lastPoiTtl 是 Duration.between(捕获时刻的 now, expiresAt)，
        // 两次 now() 之间会有微秒级差异，这里允许 1 秒误差。
        Duration tolerance = Duration.ofSeconds(1);

        // poi 详情 → 24h
        decorator.detail("B00140B59N");
        assertThat(l2.lastPoiTtl)
                .isCloseTo(Duration.ofHours(24), tolerance);

        // TRANSIT 路径 → 6h
        decorator.direction(transit());
        assertThat(l2.lastRouteTtl)
                .isCloseTo(Duration.ofHours(6), tolerance);

        // WALKING 路径 → 12h
        decorator.direction(walking());
        assertThat(l2.lastRouteTtl)
                .isCloseTo(Duration.ofHours(12), tolerance);
    }

    private static RouteQuery transit() {
        return new RouteQuery(new MapPoint(113.269, 22.988),
                new MapPoint(113.245448, 23.12715), "TRANSIT", "广州");
    }

    private static RouteQuery walking() {
        return new RouteQuery(new MapPoint(113.269, 22.988),
                new MapPoint(113.245448, 23.12715), "WALKING", "广州");
    }

    private static final class FakeMap implements PoiSearchService, RouteProvider {

        @Override
        public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
            return List.of(candidate());
        }

        @Override
        public PoiCandidate detail(String amapPoiId) {
            return candidate();
        }

        @Override
        public RouteResult direction(RouteQuery query) {
            return new RouteResult(30, 5000);
        }

        private static PoiCandidate candidate() {
            return new PoiCandidate("B00140B59N", "陈家祠", "广东省", "广州市", "440100",
                    113.245448, 23.12715, "风景名胜", "110000", "中山七路");
        }
    }

    /** 记录装饰器传下来的 TTL。 */
    private static final class CapturingL2 extends L2CacheRepository {

        Duration lastPoiTtl;
        Duration lastRouteTtl;

        CapturingL2() {
            super(null, null);
        }

        @Override
        public PoiDetailHit poi(String amapPoiId) {
            return PoiDetailHit.miss();
        }

        @Override
        public void putPoi(String amapPoiId, PoiCandidate candidate,
                           java.time.LocalDateTime expiresAt) {
            lastPoiTtl = Duration.between(java.time.LocalDateTime.now(), expiresAt);
        }

        @Override
        public RouteHit route(String cacheKey) {
            return RouteHit.miss();
        }

        @Override
        public void putRoute(String cacheKey, String mode, String origin, String destination,
                             String city, RouteResult result,
                             java.time.LocalDateTime expiresAt) {
            lastRouteTtl = Duration.between(java.time.LocalDateTime.now(), expiresAt);
        }
    }
}