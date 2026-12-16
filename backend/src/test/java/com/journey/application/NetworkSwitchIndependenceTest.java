package com.journey.application;

import com.journey.domain.enums.JobStage;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.engine.EngineConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 评审返修验收测试。
 *
 * <p>P1-2：四个规则开关<b>相互独立</b>——只关 R1.1 不应连带关掉 R1.2/R2.1/R2.2。
 * <p>P1-3：POI 与 route 共享 3QPS 单桶后，正常全链<b>不出现</b> RATE_LIMITED。
 */
class NetworkSwitchIndependenceTest {

    private static final String SNAPSHOT = """
            {
              "tripId": 1,
              "destinationCity": "广州",
              "pace": "STANDARD",
              "budgetMin": 0,
              "budgetMax": 800,
              "origin": {"name": "广州南站", "lng": 113.269, "lat": 22.988},
              "tags": ["博物馆"],
              "transportMode": "TRANSIT",
              "days": [
                {"dayNo": 1, "date": "2026-12-12", "dayStartTime": "09:00", "items": [
                  {"itemId": 1, "orderNo": 1, "poiName": "陈家祠", "amapPoiId": "B00140B59N",
                   "lng": 113.245448, "lat": 23.12715, "requestedStartTime": "09:30", "bufferMin": 10}
                ]}
              ]
            }
            """;

    /** 友好的 fake：正常返回，记录调用次数。 */
    private static final class FakeMap implements PoiSearchService, RouteProvider {

        final AtomicInteger detailCalls = new AtomicInteger();
        final AtomicInteger routeCalls = new AtomicInteger();

        @Override
        public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
            return List.of(candidate());
        }

        @Override
        public PoiCandidate detail(String amapPoiId) {
            detailCalls.incrementAndGet();
            return candidate();
        }

        @Override
        public RouteResult direction(RouteQuery query) {
            routeCalls.incrementAndGet();
            return new RouteResult(15, 4200);
        }

        private static PoiCandidate candidate() {
            return new PoiCandidate("B00140B59N", "陈家祠", "广东省", "广州市", "440100",
                    113.245448, 23.12715, "风景名胜", "110000", "中山七路");
        }
    }

    /** 开关可控的配置服务：用 EngineConfig 直接构造。 */
    private RuleSetOrchestrator orchestrator(FakeMap map, RuleProperties props,
                                             boolean r11, boolean r12, boolean r21, boolean r22) {
        ValidationFixtures.FakeData local = ValidationFixtures.data();
        ObjectMapper mapper = new ObjectMapper();
        DefaultConfigService config = new DefaultConfigService(mapper, props) {
            @Override
            public EngineConfig effective() {
                EngineConfig b = super.effective();
                return new EngineConfig(
                        b.easyBudgetMinutes(), b.standardBudgetMinutes(), b.compactBudgetMinutes(),
                        b.defaultBufferMin(), b.fallbackDurationMin(),
                        b.detourThreshold(), b.coverageThreshold(),
                        b.rulesetVersion(), b.ruleVersion(),
                        b.similarityThreshold(), b.commuteDeviationThreshold(),
                        r11, r12, r21, r22,
                        true, true, true, true, false, 10, 7, "09:00");
            }
        };
        return new RuleSetOrchestrator(
                new SnapshotTripInputParser(mapper), () -> local, mapper, config,
                null, map, map, props);
    }

    private RuleProperties propsWith(boolean r11, boolean r12, boolean r21, boolean r22) {
        RuleProperties props = new RuleProperties();
        props.setSwitches(new java.util.HashMap<>(java.util.Map.of(
                "R1.1", r11, "R1.2", r12, "R2.1", r21, "R2.2", r22)));
        return props;
    }

    // ---------------------------------------------------------------- P1-2

    @Test
    void disablingR11KeepsOtherNetworkRulesActive() {
        FakeMap map = new FakeMap();
        RuleProperties props = propsWith(false, true, true, true);
        RuleSetOrchestrator orchestrator = orchestrator(map, props, false, true, true, true);

        orchestrator.validate(SNAPSHOT, StageSink.NOOP);

        // 联网仍在：通勤路径规划必须被调用（R2.3/R2.4 依赖它）
        assertThat(map.routeCalls.get())
                .as("关掉 R1.1 不应连带关掉 R1.2/R2.1/R2.2")
                .isGreaterThan(0);
    }

    @Test
    void onlyR22EnabledStillUsesNetwork() {
        FakeMap map = new FakeMap();
        RuleProperties props = propsWith(false, false, false, true);
        RuleSetOrchestrator orchestrator = orchestrator(map, props, false, false, false, true);

        orchestrator.validate(SNAPSHOT, StageSink.NOOP);

        assertThat(map.routeCalls.get()).isGreaterThan(0);
    }

    @Test
    void allSwitchesOffFallsBackToLocal() {
        FakeMap map = new FakeMap();
        RuleProperties props = propsWith(false, false, false, false);
        RuleSetOrchestrator orchestrator = orchestrator(map, props, false, false, false, false);

        orchestrator.validate(SNAPSHOT, StageSink.NOOP);

        assertThat(map.routeCalls.get()).isZero();
        assertThat(map.detailCalls.get()).isZero();
    }

    // ---------------------------------------------------------------- P1-3

    /**
     * 共享桶下，连续多段通勤 + 多次 POI 检索<b>不应出现 RATE_LIMITED</b>。
     *
     * <p>用真实的 {@link com.journey.infra.ratelimit.OutboundRateLimiter}（3QPS 共享），
     * 走 6 次调用：等待令牌而非直接拒绝。
     */
    @Test
    void sharedBucketDoesNotProduceRateLimitedOnNormalFlow() {
        RateLimitProperties rl = new RateLimitProperties();
        rl.setSharedQps(3);
        rl.setAcquireTimeoutMillis(5000);   // 足够等待 6 次调用
        com.journey.infra.ratelimit.OutboundRateLimiter limiter =
                new com.journey.infra.ratelimit.OutboundRateLimiter(rl);

        FakeMap map = new FakeMap();
        AtomicInteger rateLimited = new AtomicInteger();

        for (int i = 0; i < 3; i++) {
            try {
                limiter.acquirePoi();
                map.detail("B00140B59N");
                limiter.acquireRoute();
                map.direction(new RouteQuery(new MapPoint(113.269, 22.988),
                        new MapPoint(113.245448, 23.12715), "TRANSIT", "广州"));
            } catch (MapServiceException ex) {
                if (ex.reason() == UnknownReason.RATE_LIMITED) {
                    rateLimited.incrementAndGet();
                }
            }
        }

        assertThat(rateLimited.get())
                .as("共享 3QPS 桶下 6 次调用应等待而非拒绝")
                .isZero();
    }

    /** 共享桶确实在起作用：极短超时下连续调用会被拒。 */
    @Test
    void sharedBucketRejectsWhenTimeoutTooShort() {
        RateLimitProperties rl = new RateLimitProperties();
        rl.setSharedQps(3);
        rl.setAcquireTimeoutMillis(5);
        com.journey.infra.ratelimit.OutboundRateLimiter limiter =
                new com.journey.infra.ratelimit.OutboundRateLimiter(rl);

        limiter.acquirePoi();     // 第一次立即放行
        // 第二次必须等待 1/QPS（约 334ms），而超时只有 5ms → 抛 RATE_LIMITED
        org.assertj.core.api.Assertions.assertThatThrownBy(limiter::acquireRoute)
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.RATE_LIMITED);
    }
}