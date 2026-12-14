package com.journey.domain.validation.repair;

import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.data.CategoryRule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 4.4 修正引擎单测公共夹具。
 */
final class RepairTestSupport {

    private RepairTestSupport() {
    }

    static ValidationFixtures.FakeData baseData() {
        ValidationFixtures.FakeData data = ValidationFixtures.data();
        data.rule(1L, "museum", "museum", 60, "INDOOR", 1);
        return data;
    }

    static EngineConfig config() {
        return EngineConfig.defaults();
    }

    static List<Finding> validateFull(TripInput trip, RuleDataProvider data) {
        return new ValidationEngine(config()).validate(trip, data).findings();
    }

    static Map<String, Integer> findingMultiset(List<Finding> findings) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Finding finding : findings) {
            String ref = finding.itemRef() == null
                    ? "TRIP"
                    : finding.itemRef().dayNo() + ":" + finding.itemRef().orderNo();
            String key = finding.ruleCode() + "|" + finding.level() + "|" + ref + "|" + finding.penalty();
            counts.merge(key, 1, Integer::sum);
        }
        return counts;
    }

    static TripInput replaceItem(TripInput trip, int dayNo, PlanItem replacement) {
        List<DayPlan> days = new ArrayList<>();
        for (DayPlan day : trip.days()) {
            if (day.dayNo() == dayNo) {
                List<PlanItem> items = new ArrayList<>();
                for (PlanItem item : day.items()) {
                    items.add(item.orderNo() != null && item.orderNo().equals(replacement.orderNo())
                            ? replacement : item);
                }
                days.add(new DayPlan(day.dayNo(), day.date(), day.dayStartTime(), items));
            } else {
                days.add(day);
            }
        }
        return new TripInput(trip.tripId(), trip.destinationCity(), trip.pace(),
                trip.budgetMin(), trip.budgetMax(), trip.tags(), trip.origin(),
                trip.transportMode(), days);
    }

    static PlanItem withRequested(PlanItem item, String hhmm) {
        return new PlanItem(item.itemId(), item.orderNo(), item.amapPoiId(), item.poiName(),
                item.lng(), item.lat(), item.categoryRuleKey(), item.poiType(), item.poiTypecode(),
                item.durationMin(), item.durationSource(), item.environment(),
                hhmm == null ? null : java.time.LocalTime.parse(hhmm),
                item.declaredCommuteMin(), item.bufferMin(), item.transportMode(),
                item.fixedBooking(), item.mustVisit(), item.tags());
    }

    static PlanItem withFixed(PlanItem item, boolean fixed) {
        return new PlanItem(item.itemId(), item.orderNo(), item.amapPoiId(), item.poiName(),
                item.lng(), item.lat(), item.categoryRuleKey(), item.poiType(), item.poiTypecode(),
                item.durationMin(), item.durationSource(), item.environment(),
                item.requestedStartTime(), item.declaredCommuteMin(), item.bufferMin(),
                item.transportMode(), fixed, item.mustVisit(), item.tags());
    }

    static PlanItem withMustVisit(PlanItem item, boolean mustVisit) {
        return new PlanItem(item.itemId(), item.orderNo(), item.amapPoiId(), item.poiName(),
                item.lng(), item.lat(), item.categoryRuleKey(), item.poiType(), item.poiTypecode(),
                item.durationMin(), item.durationSource(), item.environment(),
                item.requestedStartTime(), item.declaredCommuteMin(), item.bufferMin(),
                item.transportMode(), item.fixedBooking(), mustVisit, item.tags());
    }

    static final class CountingNetworkProvider implements RuleDataProvider {

        private final ValidationFixtures.FakeData base;
        private final Map<String, PoiLookup> lookups = new HashMap<>();
        final List<String> lookupCalls = new ArrayList<>();
        final List<String> commuteCalls = new ArrayList<>();
        private boolean network = true;

        CountingNetworkProvider(ValidationFixtures.FakeData base) {
            this.base = base;
        }

        CountingNetworkProvider lookup(String key, PoiLookup lookup) {
            lookups.put(key, lookup);
            return this;
        }

        CountingNetworkProvider network(boolean value) {
            this.network = value;
            return this;
        }

        void resetCalls() {
            lookupCalls.clear();
            commuteCalls.clear();
        }

        @Override
        public boolean supportsNetworkRules() {
            return network;
        }

        @Override
        public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
            if (!network) {
                return PoiLookup.unsupported();
            }
            String key = itemKey(item);
            lookupCalls.add(key);
            PoiLookup lookup = lookups.get(key);
            if (lookup == null && item.poiName() != null) {
                lookup = lookups.get(item.poiName());
            }
            return lookup == null ? PoiLookup.found(List.of()) : lookup;
        }

        @Override
        public CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                             PlanItem previous, PlanItem current) {
            String from = previous == null ? "ORIGIN" : itemKey(previous);
            commuteCalls.add(from + ">" + itemKey(current));
            Integer minutes = base.commuteMinutes(trip, day, previous, current);
            return minutes == null ? CommuteOutcome.failed(null) : CommuteOutcome.ok(minutes);
        }

        @Override
        public Integer commuteMinutes(TripInput trip, DayPlan day,
                                      PlanItem previous, PlanItem current) {
            return base.commuteMinutes(trip, day, previous, current);
        }

        @Override
        public List<CategoryRule> categoryRules() {
            return base.categoryRules();
        }

        @Override
        public com.journey.domain.validation.data.PoiKnowledge knowledgeOf(PlanItem item) {
            return base.knowledgeOf(item);
        }

        @Override
        public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
            return base.openPeriodOf(item, date);
        }

        @Override
        public PriceRange priceOf(PlanItem item) {
            return base.priceOf(item);
        }

        @Override
        public Set<String> tagsOf(PlanItem item) {
            return base.tagsOf(item);
        }

        private static String itemKey(PlanItem item) {
            if (item == null) {
                return "null";
            }
            if (item.amapPoiId() != null && !item.amapPoiId().isBlank()) {
                return item.amapPoiId();
            }
            return item.poiName() == null ? "?" : item.poiName();
        }
    }
}
