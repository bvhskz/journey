package com.journey.domain.validation;

import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.ClosedDate;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PriceRange;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 规则引擎单测夹具：构造 TripInput 与内存版 RuleDataProvider。
 *
 * <p>默认值：STANDARD 节奏、预算 100–300、出发地已给出、每段通勤 10 分钟、
 * 开放 09:00–17:00（lastEntry 16:00）、价格 100–200、无偏好标签。
 */
public final class ValidationFixtures {

    public static final LocalDate DATE = LocalDate.of(2026, 12, 12);
    public static final LocalTime DAY_START = LocalTime.of(9, 0);
    public static final OpenPeriodInfo DEFAULT_OPEN = new OpenPeriodInfo(
            false,
            List.of(new OpenSegment(LocalTime.of(9, 0), LocalTime.of(17, 0), LocalTime.of(16, 0))),
            "TEST");

    private ValidationFixtures() {
    }

    // ---------------------------------------------------------------- TripInput

    public static TripBuilder trip() {
        return new TripBuilder();
    }

    public static TripInput trip(PlanItem... items) {
        return trip().day(1, DATE, DAY_START, List.of(items)).build();
    }

    public static DayPlan day(List<PlanItem> items) {
        return new DayPlan(1, DATE, DAY_START, items);
    }

    public static ItemBuilder item(int orderNo, String name) {
        return new ItemBuilder(orderNo, name);
    }

    public static ItemBuilder item(int orderNo, String name, double lng, double lat) {
        return new ItemBuilder(orderNo, name).lng(lng).lat(lat);
    }

    public static final class TripBuilder {

        private final List<DayPlan> days = new ArrayList<>();
        private String pace = "STANDARD";
        private Integer budgetMin = 100;
        private Integer budgetMax = 300;
        private List<String> tags = List.of();
        private Origin origin = new Origin("广州南站", 113.264, 23.129);
        private String transportMode = "TRANSIT";

        public TripBuilder day(int dayNo, LocalDate date, LocalTime start, List<PlanItem> items) {
            days.add(new DayPlan(dayNo, date, start, items));
            return this;
        }

        public TripBuilder day(List<PlanItem> items) {
            return day(1, DATE, DAY_START, items);
        }

        public TripBuilder pace(String pace) {
            this.pace = pace;
            return this;
        }

        public TripBuilder budget(Integer min, Integer max) {
            this.budgetMin = min;
            this.budgetMax = max;
            return this;
        }

        public TripBuilder tags(String... tags) {
            this.tags = List.of(tags);
            return this;
        }

        public TripBuilder origin(Origin origin) {
            this.origin = origin;
            return this;
        }

        public TripInput build() {
            return new TripInput(1L, "广州", pace, budgetMin, budgetMax, tags, origin, transportMode, days);
        }
    }

    public static final class ItemBuilder {

        private final Integer orderNo;
        private final String poiName;
        private Long itemId;
        private String amapPoiId;
        private Double lng;
        private Double lat;
        private String categoryRuleKey;
        private String poiType;
        private String poiTypecode;
        private Integer durationMin = 60;
        private String durationSource = "fallback_rule";
        private String environment = "UNKNOWN";
        private LocalTime requestedStartTime;
        private Integer declaredCommuteMin;
        private Integer bufferMin = 10;
        private String transportMode = "TRANSIT";
        private Boolean fixedBooking = Boolean.FALSE;
        private Boolean mustVisit = Boolean.FALSE;
        private List<String> tags = List.of();

        private ItemBuilder(Integer orderNo, String poiName) {
            this.orderNo = orderNo;
            this.poiName = poiName;
            this.itemId = orderNo == null ? null : orderNo.longValue();
        }

        public ItemBuilder lng(Double lng) {
            this.lng = lng;
            return this;
        }

        public ItemBuilder lat(Double lat) {
            this.lat = lat;
            return this;
        }

        public ItemBuilder amapPoiId(String amapPoiId) {
            this.amapPoiId = amapPoiId;
            return this;
        }

        public ItemBuilder categoryRuleKey(String categoryRuleKey) {
            this.categoryRuleKey = categoryRuleKey;
            return this;
        }

        public ItemBuilder poiType(String poiType) {
            this.poiType = poiType;
            return this;
        }

        public ItemBuilder poiTypecode(String poiTypecode) {
            this.poiTypecode = poiTypecode;
            return this;
        }

        public ItemBuilder durationMin(Integer durationMin) {
            this.durationMin = durationMin;
            return this;
        }

        public ItemBuilder durationSource(String durationSource) {
            this.durationSource = durationSource;
            return this;
        }

        public ItemBuilder environment(String environment) {
            this.environment = environment;
            return this;
        }

        public ItemBuilder requestedStartTime(String requestedStartTime) {
            this.requestedStartTime = requestedStartTime == null ? null : LocalTime.parse(requestedStartTime);
            return this;
        }

        public ItemBuilder declaredCommuteMin(Integer declaredCommuteMin) {
            this.declaredCommuteMin = declaredCommuteMin;
            return this;
        }

        public ItemBuilder bufferMin(Integer bufferMin) {
            this.bufferMin = bufferMin;
            return this;
        }

        public ItemBuilder tags(String... tags) {
            this.tags = List.of(tags);
            return this;
        }

        public PlanItem build() {
            return new PlanItem(itemId, orderNo, amapPoiId, poiName, lng, lat,
                    categoryRuleKey, poiType, poiTypecode, durationMin, durationSource,
                    environment, requestedStartTime, declaredCommuteMin, bufferMin,
                    transportMode, fixedBooking, mustVisit, tags);
        }
    }

    // ---------------------------------------------------------------- Fake data

    public static FakeData data() {
        return new FakeData();
    }

    public static String key(PlanItem item) {
        if (item.amapPoiId() != null && !item.amapPoiId().isBlank()) {
            return item.amapPoiId();
        }
        return item.poiName();
    }

    public static List<Finding> findingsOf(List<Finding> findings, RuleCode ruleCode) {
        return findings.stream().filter(f -> f.ruleCode() == ruleCode).toList();
    }

    public static Finding firstOf(List<Finding> findings, RuleCode ruleCode) {
        List<Finding> matches = findingsOf(findings, ruleCode);
        if (matches.size() != 1) {
            throw new AssertionError("Expected exactly one " + ruleCode + " finding, got " + matches.size());
        }
        return matches.get(0);
    }

    public static Finding dayFindingOf(List<Finding> findings, RuleCode ruleCode, int dayNo) {
        return findings.stream()
                .filter(f -> f.ruleCode() == ruleCode)
                .filter(f -> f.itemRef() != null
                        && Integer.valueOf(dayNo).equals(f.itemRef().dayNo())
                        && Integer.valueOf(0).equals(f.itemRef().orderNo()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No day-level " + ruleCode + " finding for day " + dayNo));
    }

    public static final class FakeData implements RuleDataProvider {

        private final List<CategoryRule> rules = new ArrayList<>();
        private final Map<String, PoiKnowledge> knowledge = new LinkedHashMap<>();
        private final Map<String, OpenPeriodInfo> openPeriods = new LinkedHashMap<>();
        private final Set<String> missingOpen = new HashSet<>();
        private final Map<String, Integer> commutes = new LinkedHashMap<>();
        private final Set<String> failedLegs = new HashSet<>();
        private final Map<String, PriceRange> prices = new LinkedHashMap<>();
        private final Set<String> missingPrices = new HashSet<>();
        private final Map<String, Set<String>> tags = new LinkedHashMap<>();
        private Integer defaultCommute = 10;
        private PriceRange defaultPrice = new PriceRange(
                new BigDecimal("100"), new BigDecimal("200"));

        @Override
        public List<CategoryRule> categoryRules() {
            return List.copyOf(rules);
        }

        @Override
        public PoiKnowledge knowledgeOf(PlanItem item) {
            return knowledge.get(key(item));
        }

        @Override
        public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
            String itemKey = key(item);
            if (missingOpen.contains(itemKey)) {
                return null;
            }
            OpenPeriodInfo info = openPeriods.get(itemKey + "|" + date);
            return info == null ? DEFAULT_OPEN : info;
        }

        @Override
        public Integer commuteMinutes(TripInput trip, DayPlan day, PlanItem previous, PlanItem current) {
            String leg = (previous == null ? "ORIGIN" : key(previous)) + ">" + key(current);
            if (failedLegs.contains(leg)) {
                return null;
            }
            Integer commute = commutes.get(leg);
            return commute == null ? defaultCommute : commute;
        }

        @Override
        public PriceRange priceOf(PlanItem item) {
            String itemKey = key(item);
            if (missingPrices.contains(itemKey)) {
                return null;
            }
            PriceRange price = prices.get(itemKey);
            if (price != null) {
                return price;
            }
            PoiKnowledge poi = knowledge.get(itemKey);
            return poi == null || poi.price() == null ? defaultPrice : poi.price();
        }

        @Override
        public Set<String> tagsOf(PlanItem item) {
            Set<String> itemTags = tags.get(key(item));
            return itemTags == null ? RuleDataProvider.super.tagsOf(item) : itemTags;
        }

        public FakeData rule(long id, String ruleKey, String pattern, int duration,
                             String environment, int priority) {
            rules.add(new CategoryRule(id, ruleKey, pattern, duration, environment, priority, 90));
            return this;
        }

        public FakeData knowledge(String itemKey, String categoryRuleKey,
                                  Integer durationOverride, String environmentOverride,
                                  PriceRange price) {
            knowledge.put(itemKey, new PoiKnowledge(null, itemKey, categoryRuleKey,
                    durationOverride, environmentOverride, List.<ClosedDate>of(), price));
            return this;
        }

        public FakeData open(String itemKey, LocalDate date, OpenSegment... segments) {
            openPeriods.put(itemKey + "|" + date, new OpenPeriodInfo(false, List.of(segments), "TEST"));
            return this;
        }

        public FakeData closed(String itemKey, LocalDate date) {
            openPeriods.put(itemKey + "|" + date, OpenPeriodInfo.closedDay("TEST"));
            return this;
        }

        public FakeData noOpenData(String itemKey) {
            missingOpen.add(itemKey);
            return this;
        }

        public FakeData commute(String from, String to, Integer minutes) {
            commutes.put(from + ">" + to, minutes);
            return this;
        }

        public FakeData failLeg(String from, String to) {
            failedLegs.add(from + ">" + to);
            return this;
        }

        public FakeData defaultCommute(Integer minutes) {
            this.defaultCommute = minutes;
            return this;
        }

        public FakeData price(String itemKey, String min, String max) {
            prices.put(itemKey, new PriceRange(new BigDecimal(min), new BigDecimal(max)));
            return this;
        }

        public FakeData missingPrice(String itemKey) {
            missingPrices.add(itemKey);
            return this;
        }

        public FakeData tags(String itemKey, String... values) {
            tags.put(itemKey, new LinkedHashSet<>(List.of(values)));
            return this;
        }

        public FakeData defaultPrice(String min, String max) {
            this.defaultPrice = new PriceRange(new BigDecimal(min), new BigDecimal(max));
            return this;
        }
    }
}
