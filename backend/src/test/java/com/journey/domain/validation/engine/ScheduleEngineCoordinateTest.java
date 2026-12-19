package com.journey.domain.validation.engine;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 3.9 前修复：导入/生成项缺坐标时，调度器用 POI 检索候选补齐再算通勤。
 *
 * <p>覆盖：候选坐标可用 → R2.x 可算；无候选/检索失败 → 现有 unknown 口径；
 * 阶段二本地 provider 不触发检索、行为不变。
 */
class ScheduleEngineCoordinateTest {

    private static final double ORIGIN_LNG = 113.269;
    private static final double ORIGIN_LAT = 22.988;

    @Test
    void fillsCoordinatesFromPoiCandidateAndSchedules() {
        AtomicInteger commuteCalls = new AtomicInteger();
        RuleDataProvider provider = provider(
                PoiLookup.found(List.of(candidate("陈家祠", 113.245, 23.127))),
                true, commuteCalls);

        ScheduleResult result = new ScheduleEngine(EngineConfig.defaults(), provider)
                .schedule(trip(item("陈家祠", null, null)));

        DaySchedule day = result.days().get(0);
        ItemSchedule item = day.items().get(0);
        assertThat(item.pathFailed()).isFalse();
        assertThat(item.item().lng()).isEqualTo(113.245);
        assertThat(item.item().lat()).isEqualTo(23.127);
        assertThat(item.commuteMin()).isEqualTo(20);
        assertThat(day.daySpanMin()).isEqualTo(90);
        assertThat(commuteCalls).hasValue(1);
    }

    @Test
    void emptyCandidatesFallsBackToPathFailureWithoutCallingRoute() {
        AtomicInteger commuteCalls = new AtomicInteger();
        RuleDataProvider provider = provider(PoiLookup.found(List.of()), true, commuteCalls);

        DaySchedule day = new ScheduleEngine(EngineConfig.defaults(), provider)
                .schedule(trip(item("不存在", null, null)))
                .days().get(0);

        assertThat(day.pathFailed()).isTrue();
        assertThat(day.pathFailureReason()).isNull();
        assertThat(day.daySpanMin()).isNull();
        assertThat(commuteCalls).hasValue(0);
    }

    @Test
    void lookupFailurePropagatesUnknownReasonToRules() {
        AtomicInteger commuteCalls = new AtomicInteger();
        RuleDataProvider provider = provider(
                PoiLookup.failed(UnknownReason.AMAP_TIMEOUT), true, commuteCalls);

        ValidationResult result = new ValidationEngine(EngineConfig.defaults())
                .validate(trip(item("陈家祠", null, null)), provider);

        DaySchedule day = result.schedule().days().get(0);
        assertThat(day.pathFailed()).isTrue();
        assertThat(day.pathFailureReason()).isEqualTo(UnknownReason.AMAP_TIMEOUT);
        assertThat(commuteCalls).hasValue(0);

        Finding r24 = result.findings().stream()
                .filter(f -> f.ruleCode() == RuleCode.R2_4)
                .findFirst()
                .orElseThrow();
        assertThat(r24.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r24.evidence().get("unknownReason")).isEqualTo("AMAP_TIMEOUT");
    }

    @Test
    void localProviderWithoutNetworkDoesNotLookupAndKeepsBehavior() {
        AtomicInteger commuteCalls = new AtomicInteger();
        AtomicInteger lookupCalls = new AtomicInteger();
        RuleDataProvider provider = new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of(categoryRule());
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return null;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
                commuteCalls.incrementAndGet();
                return 10;
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                lookupCalls.incrementAndGet();
                return PoiLookup.unsupported();
            }
        };

        DaySchedule day = new ScheduleEngine(EngineConfig.defaults(), provider)
                .schedule(trip(item("陈家祠", null, null)))
                .days().get(0);

        assertThat(day.pathFailed()).isFalse();
        assertThat(day.items().get(0).commuteMin()).isEqualTo(10);
        assertThat(day.daySpanMin()).isEqualTo(80);
        assertThat(lookupCalls).hasValue(0);
        assertThat(commuteCalls).hasValue(1);
    }

    @Test
    void resolvesOriginByNameWhenCoordinatesMissing() {
        AtomicInteger commuteCalls = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> lookedUp = new java.util.concurrent.atomic.AtomicReference<>();
        RuleDataProvider provider = new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of(categoryRule());
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return null;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                lookedUp.set(item.poiName());
                return PoiLookup.found(List.of(candidate("广州南站", ORIGIN_LNG, ORIGIN_LAT)));
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
                return 10;
            }

            @Override
            public CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                                 PlanItem previous, PlanItem current) {
                commuteCalls.incrementAndGet();
                if (trip.origin() == null || trip.origin().lng() == null || trip.origin().lat() == null) {
                    return CommuteOutcome.failed(null);
                }
                if (current == null || current.lng() == null || current.lat() == null) {
                    return CommuteOutcome.failed(null);
                }
                return CommuteOutcome.ok(20);
            }

            @Override
            public boolean supportsNetworkRules() {
                return true;
            }
        };

        DayPlan day = new DayPlan(1, LocalDate.of(2026, 12, 14), LocalTime.of(9, 0),
                List.of(item("陈家祠", 113.245, 23.127)));
        TripInput trip = new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", null, null), "TRANSIT", List.of(day));

        DaySchedule result = new ScheduleEngine(EngineConfig.defaults(), provider)
                .schedule(trip).days().get(0);

        assertThat(result.pathFailed()).isFalse();
        assertThat(result.daySpanMin()).isNotNull();
        assertThat(lookedUp.get()).isEqualTo("广州南站");
        assertThat(commuteCalls).hasValue(1);
    }

    @Test
    void originWithoutCoordinatesAndLocalProviderDoesNotLookup() {
        AtomicInteger lookupCalls = new AtomicInteger();
        RuleDataProvider provider = new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of(categoryRule());
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return null;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
                return 10;
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                lookupCalls.incrementAndGet();
                return PoiLookup.unsupported();
            }
        };

        DayPlan day = new DayPlan(1, LocalDate.of(2026, 12, 14), LocalTime.of(9, 0),
                List.of(item("陈家祠", 113.245, 23.127)));
        TripInput trip = new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", null, null), "TRANSIT", List.of(day));

        new ScheduleEngine(EngineConfig.defaults(), provider).schedule(trip);

        assertThat(lookupCalls).hasValue(0);
    }

    @Test
    void previousResolvedCoordinatesAreUsedForNextLeg() {
        AtomicInteger commuteCalls = new AtomicInteger();
        RuleDataProvider provider = provider(
                PoiLookup.found(List.of(candidate("任意", 113.3, 23.1))),
                true, commuteCalls);

        PlanItem first = item("陈家祠", null, null, 1);
        PlanItem second = item("永庆坊", null, null, 2);
        DayPlan dayPlan = new DayPlan(1, LocalDate.of(2026, 12, 14), LocalTime.of(9, 0),
                List.of(first, second));
        TripInput trip = new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", ORIGIN_LNG, ORIGIN_LAT), "TRANSIT", List.of(dayPlan));

        ScheduleResult result = new ScheduleEngine(EngineConfig.defaults(), provider).schedule(trip);
        DaySchedule day = result.days().get(0);

        assertThat(day.items()).hasSize(2);
        assertThat(day.items().get(0).item().lng()).isEqualTo(113.3);
        assertThat(day.items().get(1).item().lng()).isEqualTo(113.3);
        assertThat(day.pathFailed()).isFalse();
        assertThat(commuteCalls).hasValue(2);
    }

    // ------------------------------------------------------------ 夹具

    private static RuleDataProvider provider(PoiLookup lookup, boolean network,
                                             AtomicInteger commuteCalls) {
        return new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of(categoryRule());
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return null;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
                return 10;
            }

            @Override
            public CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                                 PlanItem previous, PlanItem current) {
                commuteCalls.incrementAndGet();
                if (current == null || current.lng() == null || current.lat() == null) {
                    return CommuteOutcome.failed(null);
                }
                if (previous != null && (previous.lng() == null || previous.lat() == null)) {
                    return CommuteOutcome.failed(null);
                }
                return CommuteOutcome.ok(20);
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                return lookup;
            }

            @Override
            public Set<String> aliasesOf(String amapPoiId) {
                return Set.of();
            }

            @Override
            public boolean supportsNetworkRules() {
                return network;
            }
        };
    }

    private static CategoryRule categoryRule() {
        return new CategoryRule(1L, "test", "test", 60, "INDOOR", 100, 90);
    }

    private static PoiCandidate candidate(String name, double lng, double lat) {
        return new PoiCandidate("P1", name, null, "广州", null, lng, lat,
                null, null, null);
    }

    private static TripInput trip(PlanItem item) {
        DayPlan day = new DayPlan(1, LocalDate.of(2026, 12, 14), LocalTime.of(9, 0),
                List.of(item));
        return new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", ORIGIN_LNG, ORIGIN_LAT), "TRANSIT", List.of(day));
    }

    private static PlanItem item(String name, Double lng, Double lat) {
        return item(name, lng, lat, 1);
    }

    private static PlanItem item(String name, Double lng, Double lat, int orderNo) {
        return new PlanItem((long) orderNo, orderNo, "P" + orderNo, name, lng, lat,
                "test", null, null, null, "test", "INDOOR",
                null, null, 10, "TRANSIT", false, false, List.of());
    }
}
