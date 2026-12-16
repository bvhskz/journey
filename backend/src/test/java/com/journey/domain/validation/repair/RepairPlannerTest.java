package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.engine.ResolvedCategory;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RepairPlannerTest {

    private static final LocalTime DAY_START = LocalTime.of(9, 0);

    private static Finding finding(RuleCode rule, FindingLevel level, Integer dayNo, Integer orderNo,
                                   int penalty, Map<String, Object> evidence) {
        ItemRef ref = dayNo == null ? null : new ItemRef(dayNo, orderNo);
        return new Finding(ref, rule, "1.0.0", level,
                evidence == null ? Map.of() : evidence, "建议", penalty, false, null);
    }

    private static PlanItem item(int order, String id, String name, double lng, double lat) {
        return ValidationFixtures.item(order, name, lng, lat)
                .amapPoiId(id)
                .categoryRuleKey("museum")
                .durationMin(60)
                .build();
    }

    private static RepairPlanner planner(RepairTestSupport.CountingNetworkProvider provider,
                                         RepairCandidateSource source) {
        return new RepairPlanner(RepairTestSupport.config(), provider, source,
                new IncrementalRevalidator(RepairTestSupport.config(), provider));
    }

    private static RepairCandidate candidate(String id, String name) {
        return new RepairCandidate(id, name, "广州", "museum", null, null,
                113.2, 23.2, 60, "INDOOR", List.of(), true, true);
    }

    private static PoiCandidate poi(String id, String name, double lng, double lat) {
        return new PoiCandidate(id, name, "广东", "广州", "440100", lng, lat, "museum", null, null);
    }

    // ------------------------------------------------------------ REPLACE_POI

    @Test
    void replaceReplacesR11FailItemWithVerifiedCandidate() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("FAKE1", PoiLookup.found(List.of(poi("OTHER", "别的地方", 113.5, 23.5))))
                .lookup("REAL1", PoiLookup.found(List.of(poi("REAL1", "真实博物馆", 113.2, 23.2))));
        PlanItem target = item(1, "FAKE1", "未核实地标", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());

        RepairPlanner planner = planner(provider,
                it -> List.of(candidate("REAL1", "真实博物馆")));
        Optional<PlannedAttempt> planned = planner.plan(
                ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        PlannedAttempt attempt = planned.get();
        assertThat(attempt.executable()).isTrue();
        assertThat(attempt.targetItem()).isEqualTo(new ItemRef(1, 1));
        assertThat(attempt.targetItemId()).isEqualTo(target.itemId());
        assertThat(attempt.signature()).contains("REPLACE_POI").contains("REAL1");
        assertThat(attempt.reason()).contains("未核实地标").contains("→").contains("真实博物馆")
                .contains("相似度");
        PlanItem replaced = attempt.newTrip().days().get(0).items().get(0);
        assertThat(replaced.amapPoiId()).isEqualTo("REAL1");
        assertThat(replaced.poiName()).isEqualTo("真实博物馆");
        assertThat(replaced.lng()).isEqualTo(113.2);
        assertThat(replaced.itemId()).isEqualTo(target.itemId());
        Finding r11After = attempt.newFindings().stream()
                .filter(f -> f.ruleCode() == RuleCode.R1_1)
                .findFirst().orElseThrow();
        assertThat(r11After.level()).isEqualTo(FindingLevel.PASS);
    }

    @Test
    void replaceDowngradesFixedBookingItemToSuggestion() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        PlanItem target = RepairTestSupport.withFixed(
                item(1, "FAKE1", "未核实地标", 113.1, 23.1), true);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());

        Optional<PlannedAttempt> planned = planner(provider,
                it -> List.of(candidate("REAL1", "真实博物馆")))
                .plan(ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("固定预约项不可替换");
        assertThat(planned.get().newTrip()).isNull();
    }

    @Test
    void replaceRejectsCandidateThatAddsNewR23Fail() {
        ValidationFixtures.FakeData base = RepairTestSupport.baseData();
        base.closed("REAL1", ValidationFixtures.DATE);
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(base);
        provider.lookup("FAKE1", PoiLookup.found(List.of(poi("OTHER", "别的地方", 113.5, 23.5))))
                .lookup("REAL1", PoiLookup.found(List.of(poi("REAL1", "真实博物馆", 113.2, 23.2))));
        PlanItem target = item(1, "FAKE1", "未核实地标", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());

        Optional<PlannedAttempt> planned = planner(provider,
                it -> List.of(candidate("REAL1", "真实博物馆")))
                .plan(ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("R2.2/R2.3/R2.4").contains("降级为建议");
    }

    @Test
    void replaceRejectsCandidateThatFailsR12CityCheck() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("FAKE1", PoiLookup.found(List.of(poi("OTHER", "别的地方", 113.5, 23.5))))
                .lookup("REAL1", PoiLookup.found(List.of(new PoiCandidate(
                        "REAL1", "真实博物馆", "广东", "深圳", "440300",
                        113.2, 23.2, "museum", null, null))));
        PlanItem target = item(1, "FAKE1", "未核实地标", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());

        Optional<PlannedAttempt> planned = planner(provider,
                it -> List.of(candidate("REAL1", "真实博物馆")))
                .plan(ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("R1.1/R1.2").contains("降级为建议");
    }

    @Test
    void replaceUpdatesDurationSourceWhenCandidateProvidesDuration() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("FAKE1", PoiLookup.found(List.of(poi("OTHER", "别的地方", 113.5, 23.5))))
                .lookup("REAL1", PoiLookup.found(List.of(poi("REAL1", "真实博物馆", 113.2, 23.2))));
        PlanItem target = item(1, "FAKE1", "未核实地标", 113.1, 23.1);
        assertThat(target.durationSource()).isEqualTo(ResolvedCategory.SOURCE_FALLBACK);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());

        Optional<PlannedAttempt> planned = planner(provider,
                it -> List.of(candidate("REAL1", "真实博物馆")))
                .plan(ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isTrue();
        PlanItem replaced = planned.get().newTrip().days().get(0).items().get(0);
        assertThat(replaced.durationMin()).isEqualTo(60);
        assertThat(replaced.durationSource())
                .as("候选自带 durationMin + categoryRuleKey 时，时长来源应更新为类别规则")
                .isEqualTo(ResolvedCategory.SOURCE_CATEGORY_RULE);
    }

    @Test
    void replaceRejectsCandidateWithDifferentKnownCategory() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        PlanItem target = item(1, "FAKE1", "未核实地标", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());
        RepairCandidate crossCategory = new RepairCandidate(
                "REAL1", "真实园林", "广州", "garden_park", null, null,
                113.2, 23.2, 90, "OUTDOOR", List.of(), true, true);

        Optional<PlannedAttempt> planned = planner(provider, it -> List.of(crossCategory))
                .plan(ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason())
                .contains("候选与目标 POI 类别不一致")
                .contains("降级为建议");
    }

    @Test
    void replaceSkipsCandidateWithSameAmapPoiIdAsTarget() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        PlanItem target = item(1, "SAME1", "未核实老名", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r11 = finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 1, 18, Map.of());
        RepairCandidate sameId = new RepairCandidate(
                "SAME1", "新名字", "广州", "museum", null, null,
                113.1, 23.1, 60, "INDOOR", List.of(), true, true);

        Optional<PlannedAttempt> planned = planner(provider, it -> List.of(sameId))
                .plan(ActionCode.REPLACE_POI, trip, List.of(r11), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason())
                .as("同 amapPoiId 仅改名受 stateHash 5 键限制，不能改出可区分状态")
                .contains("未找到可自动替换的候选")
                .contains("降级为建议");
    }

    // ------------------------------------------------------------ MOVE_TO_OPEN

    @Test
    void moveToOpenShiftsRequestedStartIntoOpenSegment() {
        ValidationFixtures.FakeData base = RepairTestSupport.baseData();
        base.open("A1", ValidationFixtures.DATE,
                new OpenSegment(LocalTime.of(10, 0), LocalTime.of(17, 0), LocalTime.of(16, 0)));
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(base).network(false);
        PlanItem target = item(1, "A1", "博物馆", 113.1, 23.1);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("poiName", "博物馆");
        evidence.put("closed", false);
        evidence.put("start", "09:20");
        evidence.put("end", "10:20");
        evidence.put("openSegments", List.of(Map.of(
                "openTime", "10:00", "closeTime", "17:00", "lastEntryTime", "16:00")));
        Finding r23 = finding(RuleCode.R2_3, FindingLevel.FAIL, 1, 1, 12, evidence);

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.MOVE_TO_OPEN, trip, List.of(r23), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable())
                .as("reason=%s", planned.get().reason()).isTrue();
        assertThat(planned.get().reason()).contains("移至 10:00 开放段");
        PlanItem shifted = planned.get().newTrip().days().get(0).items().get(0);
        assertThat(shifted.requestedStartTime()).isEqualTo(LocalTime.of(10, 0));
        assertThat(planned.get().newTrip().days()).hasSize(1);
        Finding r23After = planned.get().newFindings().stream()
                .filter(f -> f.ruleCode() == RuleCode.R2_3).findFirst().orElseThrow();
        assertThat(r23After.level()).isEqualTo(FindingLevel.PASS);
    }

    @Test
    void moveToOpenDowngradesFixedBookingItemToSuggestion() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        PlanItem target = RepairTestSupport.withFixed(item(1, "A1", "博物馆", 113.1, 23.1), true);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target)).build();
        Finding r23 = finding(RuleCode.R2_3, FindingLevel.FAIL, 1, 1, 12, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.MOVE_TO_OPEN, trip, List.of(r23), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("固定预约项不可移动");
    }

    @Test
    void moveToOpenSwapsWithAdjacentDayItemWhenShiftImpossible() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        PlanItem target = item(1, "T1", "超时项", 113.1, 23.1);
        PlanItem other = item(1, "S1", "次日项", 113.2, 23.2);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target))
                .day(2, ValidationFixtures.DATE.plusDays(1), DAY_START, List.of(other)).build();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("poiName", "超时项");
        evidence.put("closed", false);
        evidence.put("start", "09:20");
        evidence.put("end", "10:20");
        evidence.put("openSegments", List.of(Map.of(
                "openTime", "09:00", "closeTime", "10:00", "lastEntryTime", "09:30")));
        Finding r23 = finding(RuleCode.R2_3, FindingLevel.FAIL, 1, 1, 12, evidence);

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.MOVE_TO_OPEN, trip, List.of(r23), Set.of());

        assertThat(planned).isPresent();
        PlannedAttempt attempt = planned.get();
        assertThat(attempt.executable())
                .as("reason=%s", attempt.reason()).isTrue();
        assertThat(attempt.reason()).contains("与第 2 天第 1 项交换");
        assertThat(attempt.signature()).contains("swap:2:1");
        assertThat(attempt.newTrip().days()).hasSize(2);
        assertThat(attempt.newTrip().days().get(0).items().get(0).amapPoiId()).isEqualTo("S1");
        assertThat(attempt.newTrip().days().get(1).items().get(0).amapPoiId()).isEqualTo("T1");
    }

    @Test
    void moveToOpenRejectsSwapThatAddsFailOnAdjacentDay() {
        ValidationFixtures.FakeData base = RepairTestSupport.baseData();
        base.closed("T1", ValidationFixtures.DATE.plusDays(1));
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(base).network(false);
        PlanItem target = item(1, "T1", "超时项", 113.1, 23.1);
        PlanItem other = item(1, "S1", "次日项", 113.2, 23.2);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target))
                .day(2, ValidationFixtures.DATE.plusDays(1), DAY_START, List.of(other)).build();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("closed", false);
        evidence.put("start", "09:20");
        evidence.put("end", "10:20");
        evidence.put("openSegments", List.of(Map.of(
                "openTime", "09:00", "closeTime", "10:00", "lastEntryTime", "09:30")));
        Finding r23 = finding(RuleCode.R2_3, FindingLevel.FAIL, 1, 1, 12, evidence);

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.MOVE_TO_OPEN, trip, List.of(r23), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("新增 fail").contains("降级为建议");
    }

    @Test
    void moveToOpenDoesNotSwapAcrossNonAdjacentDays() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        PlanItem target = item(1, "T1", "超时项", 113.1, 23.1);
        PlanItem far = item(1, "S1", "第三天项", 113.2, 23.2);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(target))
                .day(3, ValidationFixtures.DATE.plusDays(2), DAY_START, List.of(far)).build();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("start", "09:20");
        evidence.put("end", "10:20");
        evidence.put("openSegments", List.of(Map.of(
                "openTime", "09:00", "closeTime", "10:00", "lastEntryTime", "09:30")));
        Finding r23 = finding(RuleCode.R2_3, FindingLevel.FAIL, 1, 1, 12, evidence);

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.MOVE_TO_OPEN, trip, List.of(r23), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("降级为建议");
    }

    // ------------------------------------------------------------ REOPTIMIZE_ROUTE

    @Test
    void reoptimizeReordersDayWithFixedFirstItem() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        List<PlanItem> items = List.of(
                item(1, "A", "A", 113.0, 23.0),
                item(2, "C", "C", 113.1, 23.1),
                item(3, "B", "B", 113.1, 23.0),
                item(4, "D", "D", 113.0, 23.1));
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, items).build();
        Finding r31 = finding(RuleCode.R3_1, FindingLevel.WARN, 1, 0, 5, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.REOPTIMIZE_ROUTE, trip, List.of(r31), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isTrue();
        assertThat(planned.get().reason()).contains("2-opt");
        assertThat(planned.get().targetItem()).isEqualTo(new ItemRef(1, 0));
        List<PlanItem> reordered = planned.get().newTrip().days().get(0).items();
        assertThat(reordered).extracting(PlanItem::amapPoiId)
                .containsExactly("A", "B", "C", "D");
        assertThat(reordered).extracting(PlanItem::orderNo).containsExactly(1, 2, 3, 4);
    }

    @Test
    void reoptimizeKeepsFixedBookingAnchored() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        PlanItem anchor = RepairTestSupport.withFixed(item(2, "F", "F", 113.1, 23.0), true);
        List<PlanItem> items = List.of(
                item(1, "A", "A", 113.0, 23.0),
                anchor,
                item(3, "C", "C", 113.11, 23.01),
                item(4, "B", "B", 113.11, 23.0),
                item(5, "D", "D", 113.10, 23.01));
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, items).build();
        Finding r31 = finding(RuleCode.R3_1, FindingLevel.WARN, 1, 0, 5, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.REOPTIMIZE_ROUTE, trip, List.of(r31), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isTrue();
        List<PlanItem> reordered = planned.get().newTrip().days().get(0).items();
        assertThat(reordered.get(0).amapPoiId()).isEqualTo("A");
        assertThat(reordered.get(1).amapPoiId()).isEqualTo("F");
        assertThat(reordered.get(1).orderNo()).isEqualTo(2);
        assertThat(reordered).extracting(PlanItem::orderNo).containsExactly(1, 2, 3, 4, 5);
    }

    @Test
    void reoptimizeDowngradesWhenNoImprovementPossible() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        List<PlanItem> items = List.of(
                item(1, "A", "A", 113.0, 23.0),
                item(2, "B", "B", 113.01, 23.0),
                item(3, "C", "C", 113.02, 23.0));
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, items).build();
        Finding r31 = finding(RuleCode.R3_1, FindingLevel.WARN, 1, 0, 5, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.REOPTIMIZE_ROUTE, trip, List.of(r31), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("局部最优").contains("降级为建议");
    }

    // ------------------------------------------------------------ DELETE_ITEM

    @Test
    void deleteRemovesLowestPreferenceWeightEligibleItemAndRenumbers() {
        ValidationFixtures.FakeData base = RepairTestSupport.baseData();
        base.tags("C", "博物馆");
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(base).network(false);
        PlanItem a = RepairTestSupport.withMustVisit(item(1, "A", "必去项", 113.0, 23.0), true);
        PlanItem b = RepairTestSupport.withFixed(item(2, "B", "固定项", 113.01, 23.01), true);
        PlanItem c = item(3, "C", "偏好项", 113.02, 23.02);
        PlanItem d = item(4, "D", "普通D", 113.03, 23.03);
        PlanItem e = item(5, "E", "普通E", 113.04, 23.04);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(a, b, c, d, e))
                .tags("博物馆").build();
        Finding r24 = finding(RuleCode.R2_4, FindingLevel.FAIL, 1, 0, 10, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.DELETE_ITEM, trip, List.of(r24), Set.of());

        assertThat(planned).isPresent();
        PlannedAttempt attempt = planned.get();
        assertThat(attempt.executable()).isTrue();
        assertThat(attempt.targetItem()).isEqualTo(new ItemRef(1, 5));
        assertThat(attempt.reason()).contains("普通E").contains("非固定·非必去");
        List<PlanItem> remaining = attempt.newTrip().days().get(0).items();
        assertThat(remaining).extracting(PlanItem::amapPoiId).containsExactly("A", "B", "C", "D");
        assertThat(remaining).extracting(PlanItem::orderNo).containsExactly(1, 2, 3, 4);
    }

    @Test
    void deleteDowngradesWhenOnlyFixedOrMustVisitItemsExist() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        PlanItem a = RepairTestSupport.withMustVisit(item(1, "A", "必去项", 113.0, 23.0), true);
        PlanItem b = RepairTestSupport.withFixed(item(2, "B", "固定项", 113.01, 23.01), true);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(a, b)).build();
        Finding r24 = finding(RuleCode.R2_4, FindingLevel.FAIL, 1, 0, 10, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.DELETE_ITEM, trip, List.of(r24), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("无可删除");
    }

    @Test
    void deleteDowngradesWhenOnlyOneItemOnDay() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData()).network(false);
        PlanItem only = item(1, "A", "唯一项", 113.0, 23.0);
        TripInput trip = ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START, List.of(only)).build();
        Finding r24 = finding(RuleCode.R2_4, FindingLevel.FAIL, 1, 0, 10, Map.of());

        Optional<PlannedAttempt> planned = planner(provider, RepairCandidateSource.empty())
                .plan(ActionCode.DELETE_ITEM, trip, List.of(r24), Set.of());

        assertThat(planned).isPresent();
        assertThat(planned.get().executable()).isFalse();
        assertThat(planned.get().reason()).contains("少于 1 项");
    }
}
