package com.journey.domain.validation.repair;

import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class IncrementalRevalidatorTest {

    private static final LocalTime DAY_START = LocalTime.of(9, 0);

    private static PlanItem item(int order, String id, double lng, double lat) {
        return ValidationFixtures.item(order, id, lng, lat)
                .amapPoiId(id)
                .categoryRuleKey("museum")
                .durationMin(60)
                .build();
    }

    private static TripInput twoDayTrip() {
        return ValidationFixtures.trip()
                .day(1, ValidationFixtures.DATE, DAY_START,
                        List.of(item(1, "A1", 113.00, 23.00), item(2, "A2", 113.01, 23.01)))
                .day(2, ValidationFixtures.DATE.plusDays(1), DAY_START,
                        List.of(item(1, "B1", 113.02, 23.02), item(2, "B2", 113.03, 23.03)))
                .tags("博物馆")
                .build();
    }

    @Test
    void revalidateAffectedDayMatchesFullEngineAndKeepsReusedDays() {
        ValidationFixtures.FakeData data = RepairTestSupport.baseData();
        data.tags("A1", "博物馆");
        data.tags("B1", "美食");
        TripInput trip = twoDayTrip();
        List<Finding> baseline = RepairTestSupport.validateFull(trip, data);

        PlanItem modifiedA2 = RepairTestSupport.withRequested(
                trip.days().get(0).items().get(1), "16:30");
        TripInput changed = RepairTestSupport.replaceItem(trip, 1, modifiedA2);

        IncrementalRevalidator revalidator = new IncrementalRevalidator(
                RepairTestSupport.config(), data);
        IncrementalRevalidator.RevalidationOutcome outcome =
                revalidator.revalidate(changed, baseline, Set.of(1));

        List<Finding> full = RepairTestSupport.validateFull(changed, data);
        assertThat(RepairTestSupport.findingMultiset(outcome.findings()))
                .isEqualTo(RepairTestSupport.findingMultiset(full));
        assertThat(outcome.affectedDays()).containsExactlyInAnyOrder(1);
        assertThat(outcome.reusedDays()).containsExactlyInAnyOrder(2);

        // 未受影响第 2 天 findings 原样保留
        long day2Before = baseline.stream()
                .filter(f -> f.itemRef() != null && Integer.valueOf(2).equals(f.itemRef().dayNo()))
                .count();
        long day2After = outcome.findings().stream()
                .filter(f -> f.itemRef() != null && Integer.valueOf(2).equals(f.itemRef().dayNo()))
                .count();
        assertThat(day2After).isEqualTo(day2Before);
    }

    @Test
    void onlyAffectedDayItemsAreQueriedFromProvider() {
        RepairTestSupport.CountingNetworkProvider provider =
                new RepairTestSupport.CountingNetworkProvider(RepairTestSupport.baseData());
        provider.lookup("A1", PoiLookup.found(List.of(candidate("A1", "A1"))))
                .lookup("A2", PoiLookup.found(List.of(candidate("A2", "A2"))))
                .lookup("B1", PoiLookup.found(List.of(candidate("B1", "B1"))))
                .lookup("B2", PoiLookup.found(List.of(candidate("B2", "B2"))));
        TripInput trip = twoDayTrip();
        List<Finding> baseline = RepairTestSupport.validateFull(trip, provider);
        provider.resetCalls();

        PlanItem modifiedA2 = RepairTestSupport.withRequested(
                trip.days().get(0).items().get(1), "16:30");
        TripInput changed = RepairTestSupport.replaceItem(trip, 1, modifiedA2);

        IncrementalRevalidator revalidator = new IncrementalRevalidator(
                RepairTestSupport.config(), provider);
        IncrementalRevalidator.RevalidationOutcome outcome =
                revalidator.revalidate(changed, baseline, Set.of(1));

        assertThat(outcome.reusedDays()).containsExactlyInAnyOrder(2);
        assertThat(provider.lookupCalls).containsExactlyInAnyOrder("A1", "A2");
        assertThat(provider.lookupCalls).doesNotContain("B1", "B2");
        assertThat(provider.commuteCalls).allMatch(leg -> !leg.contains("B1") && !leg.contains("B2"));
        assertThat(provider.commuteCalls).anyMatch(leg -> leg.contains("A1"));
    }

    private static PoiCandidate candidate(String id, String name) {
        return new PoiCandidate(id, name, "广东", "广州", "440100",
                113.0, 23.0, "museum", null, null);
    }
}
