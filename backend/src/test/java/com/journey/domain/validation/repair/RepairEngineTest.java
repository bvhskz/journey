package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.RunStatus;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class RepairEngineTest {

    private static final LocalTime DAY_START = LocalTime.of(9, 0);

    private static PlanItem item(int order, String id, String name, double lng, double lat) {
        return ValidationFixtures.item(order, name, lng, lat)
                .amapPoiId(id)
                .categoryRuleKey("museum")
                .durationMin(60)
                .build();
    }

    private static PoiCandidate poi(String id, String name, double lng, double lat) {
        return new PoiCandidate(id, name, "广东", "广州", "440100", lng, lat, "museum", null, null);
    }

    private static RepairCandidate candidate(String id, String name) {
        return new RepairCandidate(id, name, "广州", "museum", null, null,
                113.2, 23.2, 60, "INDOOR", List.of(), true, true);
    }

    @Test
    void convergesInOneIterationByReplacingR11FailItem() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("FAKE1", PoiLookup.found(List.of(poi("OTHER", "别的地方", 113.5, 23.5))))
                .lookup("REAL1", PoiLookup.found(List.of(poi("REAL1", "真实博物馆", 113.2, 23.2))));
        PlanItem target = item(1, "FAKE1", "未核实地标", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        List<Finding> baseline = RepairTestSupport.validateFull(trip, provider);
        assertThat(baseline).anyMatch(f -> f.ruleCode() == RuleCode.R1_1
                && f.level() == FindingLevel.FAIL);

        RepairEngine engine = new RepairEngine(RepairTestSupport.config(), provider,
                it -> List.of(candidate("REAL1", "真实博物馆")));
        RepairOutcome outcome = engine.repair(trip, baseline);

        assertThat(outcome.status()).isEqualTo(RunStatus.CONVERGED);
        assertThat(outcome.stopReason()).isEqualTo("failCount=0");
        assertThat(outcome.iterations()).isEqualTo(1);
        assertThat(outcome.baselineMetrics().failCount()).isEqualTo(1);
        assertThat(outcome.finalMetrics().failCount()).isZero();
        assertThat(outcome.finalMetrics().score()).isEqualTo(100);
        assertThat(outcome.finalTrip().days().get(0).items().get(0).amapPoiId()).isEqualTo("REAL1");
        assertThat(outcome.trace()).hasSize(1);
        RepairTrace row = outcome.trace().get(0);
        assertThat(row.iteration()).isEqualTo(1);
        assertThat(row.actionCode()).isEqualTo(ActionCode.REPLACE_POI);
        assertThat(row.targetItem()).isEqualTo(new ItemRef(1, 1));
        assertThat(row.targetItemId()).isEqualTo(target.itemId());
        assertThat(row.failCountBefore()).isEqualTo(1);
        assertThat(row.failCountAfter()).isZero();
        assertThat(row.scoreBefore()).isEqualTo(82);
        assertThat(row.scoreAfter()).isEqualTo(100);
        assertThat(row.accepted()).isTrue();
        assertThat(row.reason()).contains("真实博物馆");
        assertThat(row.stateHash()).hasSize(64);
        assertThat(outcome.finalFindings()).noneMatch(f -> f.ruleCode() == RuleCode.R1_1
                && f.level() == FindingLevel.FAIL);
    }

    @Test
    void replacesAtMostOneR11FailurePerRound() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("F1", PoiLookup.found(List.of(poi("OTHER", "别处", 113.5, 23.5))))
                .lookup("F2", PoiLookup.found(List.of(poi("OTHER", "别处", 113.5, 23.5))))
                .lookup("R1", PoiLookup.found(List.of(poi("R1", "真实一", 113.2, 23.2))))
                .lookup("R2", PoiLookup.found(List.of(poi("R2", "真实二", 113.3, 23.3))));
        PlanItem f1 = item(1, "F1", "虚构一", 113.1, 23.1);
        PlanItem f2 = item(2, "F2", "虚构二", 113.0, 23.0);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(f1, f2)).build();
        List<Finding> baseline = RepairTestSupport.validateFull(trip, provider);
        assertThat(baseline.stream().filter(f -> f.ruleCode() == RuleCode.R1_1
                && f.level() == FindingLevel.FAIL)).hasSize(2);

        RepairEngine engine = new RepairEngine(RepairTestSupport.config(), provider, it ->
                "F1".equals(it.amapPoiId())
                        ? List.of(candidate("R1", "真实一"))
                        : List.of(candidate("R2", "真实二")));
        RepairOutcome outcome = engine.repair(trip, baseline);

        assertThat(outcome.status()).isEqualTo(RunStatus.CONVERGED);
        assertThat(outcome.iterations()).isEqualTo(2);
        assertThat(outcome.trace()).hasSize(2);
        assertThat(outcome.trace()).extracting(RepairTrace::iteration).containsExactly(1, 2);
        assertThat(outcome.trace()).extracting(RepairTrace::actionCode)
                .containsExactly(ActionCode.REPLACE_POI, ActionCode.REPLACE_POI);
        assertThat(outcome.trace()).allMatch(RepairTrace::accepted);
        assertThat(outcome.finalTrip().days().get(0).items())
                .extracting(PlanItem::amapPoiId).containsExactly("R1", "R2");
    }

    @Test
    void acceptsImprovingActionsEachRoundButStopsAtThreeIterations() {
        ValidationFixtures.FakeData base = ValidationFixtures.data();
        base.rule(1L, "long", "long", 300, "INDOOR", 1);
        ValidationFixtures.TripBuilder builder = ValidationFixtures.trip();
        for (int d = 1; d <= 4; d++) {
            List<PlanItem> items = new ArrayList<>();
            for (int o = 1; o <= 2; o++) {
                String id = "D" + d + "P" + o;
                base.noOpenData(id);
                items.add(ValidationFixtures.item(o, id, 113.0, 23.0)
                        .amapPoiId(id).categoryRuleKey("long").durationMin(300).build());
            }
            builder.day(d, ValidationFixtures.DATE.plusDays(d - 1), DAY_START, items);
        }
        TripInput trip = builder.build();
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(base).network(false);
        List<Finding> baseline = RepairTestSupport.validateFull(trip, provider);
        assertThat(baseline.stream().filter(f -> f.ruleCode() == RuleCode.R2_4
                && f.level() == FindingLevel.FAIL)).hasSize(4);

        RepairEngine engine = new RepairEngine(RepairTestSupport.config(), provider,
                RepairCandidateSource.empty());
        RepairOutcome outcome = engine.repair(trip, baseline);

        assertThat(outcome.status()).isEqualTo(RunStatus.NOT_CONVERGED);
        assertThat(outcome.stopReason()).isEqualTo("MAX_ITERATIONS");
        assertThat(outcome.iterations()).isEqualTo(3);
        assertThat(outcome.baselineMetrics().failCount()).isEqualTo(4);
        assertThat(outcome.finalMetrics().failCount()).isEqualTo(1);
        assertThat(outcome.finalMetrics().score())
                .isGreaterThan(outcome.baselineMetrics().score());
        assertThat(outcome.trace()).hasSize(3);
        assertThat(outcome.trace()).allMatch(row ->
                row.actionCode() == ActionCode.DELETE_ITEM && row.accepted());
        // 每轮只处理一个 R2.4 失败日；第 4 天因 3 轮上限未修
        assertThat(outcome.finalTrip().days().get(0).items()).hasSize(1);
        assertThat(outcome.finalTrip().days().get(1).items()).hasSize(1);
        assertThat(outcome.finalTrip().days().get(2).items()).hasSize(1);
        assertThat(outcome.finalTrip().days().get(3).items()).hasSize(2);
    }

    @Test
    void repeatedStateHashRollsBackAndStopsNotConverged() {
        PlanItem a = item(1, "A", "地点A", 113.0, 23.0);
        PlanItem b = item(2, "B", "地点B", 113.1, 23.1);
        TripInput baselineTrip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(a, b)).build();
        List<Finding> baselineFindings = List.of(
                new Finding(new ItemRef(1, 1), RuleCode.R2_4, "1.0.0", FindingLevel.FAIL,
                        Map.of(), null, 10, false, null),
                new Finding(new ItemRef(1, 2), RuleCode.R2_4, "1.0.0", FindingLevel.FAIL,
                        Map.of(), null, 10, false, null));
        TripInput stateB = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START,
                        List.of(item(1, "X", "地点A", 113.0, 23.0), b)).build();
        List<Finding> findingsAfterFirst = List.of(
                new Finding(new ItemRef(1, 2), RuleCode.R2_4, "1.0.0", FindingLevel.FAIL,
                        Map.of(), null, 10, false, null));
        List<Finding> findingsBackToBaseline = List.of(
                new Finding(new ItemRef(1, 1), RuleCode.R2_4, "1.0.0", FindingLevel.PASS,
                        Map.of(), null, 0, false, null));

        int[] calls = {0};
        RepairActionPlanner fakePlanner = (code, trip, findings, rejected) -> {
            if (code != ActionCode.REPLACE_POI) {
                return Optional.empty();
            }
            calls[0]++;
            if (calls[0] == 1) {
                return Optional.of(PlannedAttempt.executable(
                        ActionCode.REPLACE_POI, new ItemRef(1, 1), 1L, "sig-1", "假替换1",
                        stateB, findingsAfterFirst));
            }
            if (calls[0] == 2) {
                return Optional.of(PlannedAttempt.executable(
                        ActionCode.REPLACE_POI, new ItemRef(1, 1), 1L, "sig-2", "假替换2",
                        baselineTrip, findingsBackToBaseline));
            }
            return Optional.empty();
        };

        RepairEngine engine = new RepairEngine(fakePlanner, 3);
        RepairOutcome outcome = engine.repair(baselineTrip, baselineFindings);

        assertThat(outcome.status()).isEqualTo(RunStatus.NOT_CONVERGED);
        assertThat(outcome.stopReason()).isEqualTo("REPEATED_STATE");
        assertThat(outcome.iterations()).isEqualTo(2);
        assertThat(outcome.trace()).hasSize(2);
        assertThat(outcome.trace().get(0).accepted()).isTrue();
        RepairTrace stopped = outcome.trace().get(1);
        assertThat(stopped.accepted()).isFalse();
        assertThat(stopped.reason()).contains("重复 stateHash");
        assertThat(stopped.stateHash()).isEqualTo(ConvergenceGuard.stateHash(baselineTrip));
        assertThat(outcome.finalTrip().days().get(0).items().get(0).amapPoiId()).isEqualTo("X");
        assertThat(outcome.finalMetrics().failCount()).isEqualTo(1);
        assertThat(outcome.finalMetrics().score()).isEqualTo(90);
    }

    @Test
    void rollsBackNonImprovingDeletesAndStopsAtMaxIterations() {
        ValidationFixtures.FakeData base = RepairTestSupport.baseData();
        List<PlanItem> items = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            String id = "P" + i;
            base.noOpenData(id);
            items.add(item(i, id, "地点" + i, 113.0, 23.0));
        }
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(base).network(false);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, items).build();
        List<Finding> baseline = RepairTestSupport.validateFull(trip, provider);
        assertThat(baseline).anyMatch(f -> f.ruleCode() == RuleCode.R2_4
                && f.level() == FindingLevel.FAIL);

        RepairEngine engine = new RepairEngine(RepairTestSupport.config(), provider,
                RepairCandidateSource.empty());
        RepairOutcome outcome = engine.repair(trip, baseline);

        assertThat(outcome.status()).isEqualTo(RunStatus.NOT_CONVERGED);
        assertThat(outcome.stopReason())
                .as("iterations=%s trace=%s metrics=%s/%s", outcome.iterations(),
                        outcome.trace(), outcome.baselineMetrics(), outcome.finalMetrics())
                .isEqualTo("MAX_ITERATIONS");
        assertThat(outcome.iterations()).isEqualTo(3);
        assertThat(outcome.finalTrip()).isEqualTo(trip);
        assertThat(outcome.finalMetrics()).isEqualTo(outcome.baselineMetrics());
        assertThat(outcome.trace()).hasSize(3);
        assertThat(outcome.trace()).allMatch(row ->
                row.actionCode() == ActionCode.DELETE_ITEM && !row.accepted()
                        && row.reason().contains("字典序未严格改善"));
        assertThat(outcome.trace()).extracting(RepairTrace::targetItem)
                .extracting(ref -> ((ItemRef) ref).orderNo())
                .containsExactly(8, 7, 6);
    }

    @Test
    void downgradesFixedBookingReplacementToSuggestionWithoutChangingState() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("FAKE1", PoiLookup.found(List.of(poi("OTHER", "别的地方", 113.5, 23.5))));
        PlanItem target = RepairTestSupport.withFixed(
                item(1, "FAKE1", "未核实地标", 113.1, 23.1), true);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        List<Finding> baseline = RepairTestSupport.validateFull(trip, provider);

        RepairEngine engine = new RepairEngine(RepairTestSupport.config(), provider,
                it -> List.of(candidate("REAL1", "真实博物馆")));
        RepairOutcome outcome = engine.repair(trip, baseline);

        assertThat(outcome.status()).isEqualTo(RunStatus.NOT_CONVERGED);
        assertThat(outcome.stopReason()).isEqualTo("NO_ACTION");
        assertThat(outcome.iterations()).isEqualTo(1);
        assertThat(outcome.finalTrip()).isEqualTo(trip);
        assertThat(outcome.trace()).hasSize(1);
        RepairTrace row = outcome.trace().get(0);
        assertThat(row.actionCode()).isEqualTo(ActionCode.REPLACE_POI);
        assertThat(row.accepted()).isFalse();
        assertThat(row.reason()).contains("固定预约项不可替换");
        assertThat(row.failCountBefore()).isEqualTo(row.failCountAfter());
        assertThat(row.stateHash()).isEqualTo(ConvergenceGuard.stateHash(trip));
    }

    @Test
    void nonMvpActionIsNotPlannedByRepairPlanner() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        RepairPlanner planner = new RepairPlanner(RepairTestSupport.config(), provider,
                RepairCandidateSource.empty(),
                new IncrementalRevalidator(RepairTestSupport.config(), provider));
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START,
                        List.of(item(1, "A", "A", 113.0, 23.0))).build();
        Finding r21 = new Finding(new ItemRef(1, 1), RuleCode.R2_1, "1.0.0",
                FindingLevel.WARN, java.util.Map.of(), "建议", 4, false, null);

        assertThat(planner.plan(ActionCode.RESCHEDULE_BY_COMMUTE, trip,
                List.of(r21), java.util.Set.of())).isEmpty();
        assertThat(planner.plan(ActionCode.ADD_PREFERENCE, trip,
                List.of(r21), java.util.Set.of())).isEmpty();
        assertThat(planner.plan(ActionCode.SWAP_FOR_WEATHER, trip,
                List.of(r21), java.util.Set.of())).isEmpty();
    }

    @Test
    void engineUsesInjectedScoringCapsForRepairOutcome() {
        TripInput trip = ValidationFixtures.trip(item(1, "A", "A", 113.0, 23.0));
        List<Finding> warns = List.of(
                new Finding(new ItemRef(1, 1), RuleCode.R2_3, "1.0.0", FindingLevel.WARN,
                        Map.of(), null, 12, false, null),
                new Finding(new ItemRef(1, 2), RuleCode.R2_3, "1.0.0", FindingLevel.WARN,
                        Map.of(), null, 12, false, null),
                new Finding(new ItemRef(1, 3), RuleCode.R2_3, "1.0.0", FindingLevel.WARN,
                        Map.of(), null, 12, false, null),
                new Finding(new ItemRef(1, 4), RuleCode.R2_3, "1.0.0", FindingLevel.WARN,
                        Map.of(), null, 12, false, null));

        RepairOutcome defaults = new RepairEngine(RepairTestSupport.config(),
                ValidationFixtures.data(), RepairCandidateSource.empty())
                .repair(trip, warns);
        assertThat(defaults.finalMetrics().cappedPenalty()).isEqualTo(24);
        assertThat(defaults.finalMetrics().score()).isEqualTo(76);
        assertThat(defaults.finalFindings().stream().filter(f -> Boolean.TRUE.equals(f.capped())))
                .hasSize(2);

        RepairOutcome configured = new RepairEngine(RepairTestSupport.config(),
                ValidationFixtures.data(), RepairCandidateSource.empty(),
                3, new ScoringPolicy(5, 1))
                .repair(trip, warns);
        assertThat(configured.finalMetrics().cappedPenalty())
                .as("配置 capDay=5 时 4 条 WARN 全部计分")
                .isEqualTo(48);
        assertThat(configured.finalMetrics().score()).isEqualTo(52);
        assertThat(configured.finalFindings()).noneMatch(f -> Boolean.TRUE.equals(f.capped()));
    }
}
