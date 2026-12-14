package com.journey.application;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.engine.DaySchedule;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ScheduleEngine;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link NetworkRuleDataProvider} 测试（3.7 §4 验收项）。
 *
 * <p>覆盖：
 * <ul>
 *   <li>detail 优先，为空时退回名称检索</li>
 *   <li>空候选是 {@code found(空)}，不是 failed</li>
 *   <li>外部失败保留原因码</li>
 *   <li>origin 缺坐标 → failed，不是 0 分钟</li>
 *   <li>无路线 → failed</li>
 *   <li>transportMode 缺省用行程级</li>
 *   <li>本地方法全部委托</li>
 * </ul>
 */
class NetworkRuleDataProviderTest {

    private FakeMap map;
    private NetworkRuleDataProvider provider;
    private ValidationFixtures.FakeData local;

    @BeforeEach
    void setUp() {
        local = ValidationFixtures.data();
        map = new FakeMap();
        provider = new NetworkRuleDataProvider(local, map, map);
    }

    // ---------------------------------------------------------------- 开关

    @Test
    void supportsNetworkRulesIsTrue() {
        assertThat(provider.supportsNetworkRules()).isTrue();
    }

    @Test
    void localMethodsAreDelegated() {
        // 类别规则来自本地夹具
        assertThat(provider.categoryRules()).isEqualTo(local.categoryRules());
    }

    // ---------------------------------------------------------------- POI 检索

    @Test
    void detailIsPreferredWhenAmapIdPresent() {
        PoiLookup lookup = provider.poiLookupOf(trip(), itemWithId("B00140B59N", "陈家祠"));

        assertThat(lookup.supported()).isTrue();
        assertThat(lookup.failed()).isFalse();
        assertThat(lookup.candidates()).hasSize(1);
        assertThat(map.detailCalls).isEqualTo(1);
        assertThat(map.searchCalls).isZero();   // 没走检索
    }

    @Test
    void fallsBackToSearchWhenDetailNull() {
        map.detailReturnsNull = true;

        PoiLookup lookup = provider.poiLookupOf(trip(), itemWithId("B_NOT_EXIST", "陈家祠"));

        assertThat(lookup.failed()).isFalse();
        assertThat(map.detailCalls).isEqualTo(1);
        assertThat(map.searchCalls).isEqualTo(1);   // 退回了检索
    }

    @Test
    void searchesByNameWhenNoAmapId() {
        PoiLookup lookup = provider.poiLookupOf(trip(), itemWithId(null, "陈家祠"));

        assertThat(lookup.failed()).isFalse();
        assertThat(map.detailCalls).isZero();
        assertThat(map.searchCalls).isEqualTo(1);
    }

    @Test
    void emptyCandidatesAreFoundNotFailed() {
        map.searchEmpty = true;

        PoiLookup lookup = provider.poiLookupOf(trip(), itemWithId(null, "不存在的地方"));

        assertThat(lookup.failed()).isFalse();      // 不是 failed
        assertThat(lookup.supported()).isTrue();
        assertThat(lookup.candidates()).isEmpty();  // 是「确实没有」
    }

    @Test
    void searchFailureKeepsReason() {
        map.failure = UnknownReason.AMAP_TIMEOUT;

        PoiLookup lookup = provider.poiLookupOf(trip(), itemWithId(null, "陈家祠"));

        assertThat(lookup.failed()).isTrue();
        assertThat(lookup.failure()).isEqualTo(UnknownReason.AMAP_TIMEOUT);
    }

    @Test
    void cityIsHintNotFilterForCrossCityCandidates() {
        provider.poiLookupOf(trip(), itemWithId(null, "陈家祠"));

        // R1.2 需要跨城候选：查询里 city 只作提示，不限制返回
        assertThat(map.lastQuery.city()).isEqualTo("广州");
        assertThat(map.lastQuery.types()).isEmpty();     // 不加类型过滤
        assertThat(map.lastQuery.limit()).isEqualTo(3);  // Top3
    }

    // ---------------------------------------------------------------- 通勤

    @Test
    void commuteUsesOriginForFirstItem() {
        CommuteOutcome outcome = provider.commuteOutcome(trip(), day(), null,
                itemWithCoords(113.245448, 23.12715));

        assertThat(outcome.failed()).isFalse();
        assertThat(outcome.minutes()).isEqualTo(43);
        assertThat(map.lastRoute.origin().lng()).isEqualTo(113.269);
    }

    @Test
    void missingOriginReturnsFailedNotZero() {
        TripInput noOrigin = new TripInput(1L, "广州", "STANDARD", 0, 800, List.of(),
                null, "TRANSIT", List.of());

        CommuteOutcome outcome = provider.commuteOutcome(noOrigin, day(), null,
                itemWithCoords(113.245448, 23.12715));

        assertThat(outcome.failed()).isTrue();
        assertThat(outcome.minutes()).isNull();
        assertThat(map.routeCalls).isZero();   // 根本没调路径规划
    }

    @Test
    void originWithoutCoordinatesReturnsFailed() {
        TripInput partialOrigin = new TripInput(1L, "广州", "STANDARD", 0, 800, List.of(),
                new com.journey.domain.validation.model.Origin("广州南站", null, null),
                "TRANSIT", List.of());

        CommuteOutcome outcome = provider.commuteOutcome(partialOrigin, day(), null,
                itemWithCoords(113.245448, 23.12715));

        assertThat(outcome.failed()).isTrue();
    }

    @Test
    void itemWithoutCoordinatesReturnsFailed() {
        CommuteOutcome outcome = provider.commuteOutcome(trip(), day(), null,
                itemWithCoords(null, null));

        assertThat(outcome.failed()).isTrue();
    }

    @Test
    void nullRouteReturnsFailed() {
        map.routeReturnsNull = true;

        CommuteOutcome outcome = provider.commuteOutcome(trip(), day(), null,
                itemWithCoords(113.245448, 23.12715));

        assertThat(outcome.failed()).isTrue();
        assertThat(outcome.minutes()).isNull();   // 不是 0
    }

    @Test
    void routeFailureKeepsReason() {
        map.failure = UnknownReason.RATE_LIMITED;

        CommuteOutcome outcome = provider.commuteOutcome(trip(), day(), null,
                itemWithCoords(113.245448, 23.12715));

        assertThat(outcome.failed()).isTrue();
        assertThat(outcome.failure()).isEqualTo(UnknownReason.RATE_LIMITED);
    }

    @Test
    void itemTransportModeOverridesTripMode() {
        provider.commuteOutcome(trip(), day(), null, itemWithMode("WALKING"));

        assertThat(map.lastRoute.transportMode()).isEqualTo("WALKING");
    }

    @Test
    void tripTransportModeUsedWhenItemHasNone() {
        provider.commuteOutcome(trip(), day(), null, itemWithMode(null));

        assertThat(map.lastRoute.transportMode()).isEqualTo("TRANSIT");
    }

    @Test
    void subsequentItemUsesPreviousCoordinates() {
        provider.commuteOutcome(trip(), day(), itemWithCoords(113.245448, 23.12715),
                itemWithCoords(113.324521, 23.106428));

        assertThat(map.lastRoute.origin().lng()).isEqualTo(113.245448);
    }

    // ---------------------------------------------------------------- 坐标补全集成（A 的 ScheduleEngine）

    @Test
    void scheduleEngineUsesNetworkProviderCandidateCoordinates() {
        PlanItem item = item(null, "陈家祠", null, null, null);
        TripInput trip = new TripInput(1L, "广州", "STANDARD", 0, 800, List.of("博物馆"),
                new Origin("广州南站", 113.269, 22.988), "TRANSIT",
                List.of(new DayPlan(1, LocalDate.of(2026, 12, 19), LocalTime.of(9, 0),
                        List.of(item))));

        ScheduleResult result = new ScheduleEngine(EngineConfig.defaults(), provider).schedule(trip);
        DaySchedule day = result.days().get(0);

        assertThat(day.pathFailed()).isFalse();
        assertThat(day.items().get(0).item().lng()).isEqualTo(113.245448);
        assertThat(day.items().get(0).item().lat()).isEqualTo(23.12715);
        assertThat(day.items().get(0).commuteMin()).isEqualTo(43);
        assertThat(day.daySpanMin()).isNotNull();
    }

    @Test
    void lookupFailurePropagatesUnknownToR24ThroughNetworkProvider() {
        map.failure = UnknownReason.AMAP_TIMEOUT;
        PlanItem item = item(null, "陈家祠", null, null, null);
        TripInput trip = new TripInput(1L, "广州", "STANDARD", 0, 800, List.of("博物馆"),
                new Origin("广州南站", 113.269, 22.988), "TRANSIT",
                List.of(new DayPlan(1, LocalDate.of(2026, 12, 19), LocalTime.of(9, 0),
                        List.of(item))));

        var result = new ValidationEngine(EngineConfig.defaults()).validate(trip, provider);
        DaySchedule day = result.schedule().days().get(0);
        assertThat(day.pathFailed()).isTrue();
        assertThat(day.pathFailureReason()).isEqualTo(UnknownReason.AMAP_TIMEOUT);

        Finding r24 = result.findings().stream()
                .filter(f -> f.ruleCode() == RuleCode.R2_4)
                .findFirst().orElseThrow();
        assertThat(r24.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r24.evidence().get("unknownReason")).isEqualTo("AMAP_TIMEOUT");
    }

    // ---------------------------------------------------------------- 夹具

    private static TripInput trip() {
        return new TripInput(1L, "广州", "STANDARD", 0, 800, List.of("博物馆"),
                new com.journey.domain.validation.model.Origin("广州南站", 113.269, 23.005),
                "TRANSIT", List.of());
    }

    private static DayPlan day() {
        return new DayPlan(1, java.time.LocalDate.of(2026, 12, 12),
                java.time.LocalTime.of(9, 0), List.of());
    }

    private static PlanItem itemWithId(String amapId, String name) {
        return item(amapId, name, 113.245448, 23.12715, null);
    }

    private static PlanItem itemWithCoords(Double lng, Double lat) {
        return item(null, "某地", lng, lat, null);
    }

    private static PlanItem itemWithMode(String mode) {
        return item(null, "某地", 113.245448, 23.12715, mode);
    }

    private static PlanItem item(String amapId, String name, Double lng, Double lat, String mode) {
        return new PlanItem(null, 1, amapId, name, lng, lat,
                null, null, null, 60, null, null,
                null, null, 10, mode, false, false, List.of());
    }

    /** 可控 fake 地图。 */
    private static final class FakeMap implements PoiSearchService, RouteProvider {

        int detailCalls;
        int searchCalls;
        int routeCalls;
        boolean detailReturnsNull;
        boolean searchEmpty;
        boolean routeReturnsNull;
        UnknownReason failure;
        PoiSearchQuery lastQuery;
        RouteQuery lastRoute;

        @Override
        public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
            searchCalls++;
            lastQuery = query;
            if (failure != null) {
                throw new MapServiceException(failure, "fake");
            }
            if (searchEmpty) {
                return List.of();
            }
            return List.of(new PoiCandidate("B00140B59N", "陈家祠", "广东省", "广州市",
                    "440100", 113.245448, 23.12715, "风景名胜", "110000", "中山七路"));
        }

        @Override
        public PoiCandidate detail(String amapPoiId) {
            detailCalls++;
            if (failure != null) {
                throw new MapServiceException(failure, "fake");
            }
            return detailReturnsNull ? null : new PoiCandidate(amapPoiId, "陈家祠", "广东省",
                    "广州市", "440100", 113.245448, 23.12715, "风景名胜", "110000", "中山七路");
        }

        @Override
        public RouteResult direction(RouteQuery query) {
            routeCalls++;
            lastRoute = query;
            if (failure != null) {
                throw new MapServiceException(failure, "fake");
            }
            return routeReturnsNull ? null : new RouteResult(43, 14200);
        }
    }
}