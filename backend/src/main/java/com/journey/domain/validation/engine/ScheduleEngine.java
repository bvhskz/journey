package com.journey.domain.validation.engine;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.util.TimeUtil;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 调度引擎：类别匹配 + 逐日时间轴推导。
 *
 * <p>类别匹配口径与 {@code V2__seed_category_rules.sql} 一致：类别键优先；
 * 否则按 {@code amap_type_pattern} 匹配（纯数字按 typecode 前缀、文本按 type 路径包含），
 * 多命中时 priority 降序 → 匹配项长度降序 → id 升序。未命中使用兜底时长并产生
 * {@code UNKNOWN_CATEGORY}（warn，penalty 2，不静默通过）。
 *
 * <p>调度口径：earliest = cursor + commute + buffer；planned = max(earliest, requested)；
 * end = planned + duration。任一段路径失败后，该项及后续项时刻置空，不按 0 分钟继续算。
 */
public final class ScheduleEngine {

    public static final int DEFAULT_DAY_START_MIN = 9 * 60;

    private final EngineConfig config;
    private final RuleDataProvider data;
    private final TimelineScheduler timeline = new TimelineScheduler();

    public ScheduleEngine(EngineConfig config, RuleDataProvider data) {
        this.config = config == null ? EngineConfig.defaults() : config;
        this.data = data;
    }

    /** 缺省每日开始时刻（HH:mm，来自配置；非法/缺失回退 09:00）。 */
    private int defaultDayStartMin() {
        String raw = config.defaultDayStart();
        if (raw == null || raw.isBlank()) {
            return DEFAULT_DAY_START_MIN;
        }
        try {
            return TimeUtil.minutesOf(LocalTime.parse(raw.trim()));
        } catch (java.time.format.DateTimeParseException ex) {
            return DEFAULT_DAY_START_MIN;
        }
    }

    public ScheduleResult schedule(TripInput trip) {
        TripInput effectiveTrip = resolveOrigin(trip);
        List<Finding> auxiliary = new ArrayList<>();
        List<DaySchedule> days = new ArrayList<>(trip.days().size());
        for (DayPlan day : trip.days()) {
            days.add(scheduleDay(effectiveTrip, day, auxiliary));
        }
        return new ScheduleResult(trip, days, auxiliary);
    }

    /**
     * 出发地坐标补全：origin 只有名称、缺坐标且联网 provider 可用时，
     * 用 POI 检索补坐标（与行程项坐标补全同一口径）；失败保持原样，由 R2.x 记 unknown。
     */
    private TripInput resolveOrigin(TripInput trip) {
        if (trip == null || trip.origin() == null) {
            return trip;
        }
        Origin origin = trip.origin();
        if (origin.lng() != null && origin.lat() != null) {
            return trip;
        }
        if (origin.name() == null || origin.name().isBlank()
                || data == null || !data.supportsNetworkRules()) {
            return trip;
        }
        PlanItem probe = new PlanItem(null, 0, null, origin.name().trim(),
                null, null, null, null, null,
                null, null, null, null, null, null, null,
                null, null, List.of());
        PoiLookup lookup = data.poiLookupOf(trip, probe);
        if (lookup == null || !lookup.supported() || lookup.failed()) {
            return trip;
        }
        for (PoiCandidate candidate : lookup.candidates()) {
            if (candidate != null && candidate.lng() != null && candidate.lat() != null) {
                return new TripInput(trip.tripId(), trip.destinationCity(), trip.pace(),
                        trip.budgetMin(), trip.budgetMax(), trip.tags(),
                        new Origin(origin.name(), candidate.lng(), candidate.lat()),
                        trip.transportMode(), trip.days());
            }
        }
        return trip;
    }

    private DaySchedule scheduleDay(TripInput trip, DayPlan day, List<Finding> auxiliary) {
        List<PlanItem> items = new ArrayList<>(day.items());
        items.sort(Comparator.comparingInt(item ->
                item.orderNo() == null ? Integer.MAX_VALUE : item.orderNo()));

        int dayStart = day.dayStartTime() == null
                ? defaultDayStartMin()
                : TimeUtil.minutesOf(day.dayStartTime());
        int cursor = dayStart;
        PlanItem previous = null;
        boolean pathFailed = false;
        UnknownReason pathFailureReason = null;
        int commuteTotal = 0;
        int durationTotal = 0;
        int bufferTotal = 0;

        List<ItemSchedule> schedules = new ArrayList<>(items.size());
        for (PlanItem item : items) {
            // 3.9 前修复：导入/生成项可能只有名称，先按 POI 检索补坐标再调度。
            GeoResolution geo = resolveCoordinates(trip, item);
            PlanItem resolved = geo.item();
            ResolvedCategory category = resolveCategory(resolved);
            if (!category.matched()) {
                auxiliary.add(unknownCategory(day, resolved, category));
            }
            int buffer = resolved.bufferMin() == null
                    ? config.defaultBufferMin()
                    : Math.max(0, resolved.bufferMin());

            CommuteOutcome commute;
            if (pathFailed) {
                commute = CommuteOutcome.failed(null);
            } else if (geo.failure() != null) {
                // POI 检索失败导致坐标不可得：保留原因码，按路径失败处理。
                commute = CommuteOutcome.failed(geo.failure());
            } else if (data.supportsNetworkRules() && !hasCoordinates(resolved)) {
                // 联网 provider 但检索成功仍无坐标：不发起无坐标路径规划，按本地路径失败处理。
                commute = CommuteOutcome.failed(null);
            } else {
                commute = data.commuteOutcome(trip, day, previous, resolved);
            }

            if (commute.failed()) {
                pathFailed = true;
                if (pathFailureReason == null) {
                    pathFailureReason = commute.failure();
                }
                schedules.add(new ItemSchedule(resolved, category, null, null, null, null, true, buffer));
            } else {
                int commuteMin = Math.max(0, commute.minutes());
                Integer requested = resolved.requestedStartTime() == null
                        ? null
                        : TimeUtil.minutesOf(resolved.requestedStartTime());
                TimelineScheduler.TimeSlot slot = timeline.computeTimes(
                        cursor, commuteMin, buffer, requested, category.durationMin());
                schedules.add(new ItemSchedule(resolved, category, commuteMin,
                        slot.earliestStartMin(), slot.plannedStartMin(), slot.endMin(), false, buffer));
                cursor = slot.endMin();
                commuteTotal += commuteMin;
                durationTotal += category.durationMin();
                bufferTotal += buffer;
            }
            previous = resolved;
        }

        Integer daySpan = null;
        int idle = 0;
        if (!pathFailed && !schedules.isEmpty()) {
            int lastEnd = schedules.get(schedules.size() - 1).endMin();
            daySpan = lastEnd - dayStart;
            idle = Math.max(0, daySpan - (commuteTotal + durationTotal + bufferTotal));
        }
        boolean originMissing = !items.isEmpty() && trip.origin() == null;
        return new DaySchedule(day, schedules, commuteTotal, durationTotal, bufferTotal,
                daySpan, idle, originMissing, pathFailed, pathFailureReason);
    }

    /**
     * 坐标补全：item 缺 lng/lat 时，用 {@link RuleDataProvider#poiLookupOf} 的候选坐标补齐。
     *
     * <p>只在联网 provider（{@link RuleDataProvider#supportsNetworkRules()}）下执行；
     * 阶段二本地夹具保持原行为。检索失败时返回原因码，由调度器按路径失败处理；
     * 成功但无候选/候选无坐标时不补，也不发起无坐标路径规划。
     */
    private GeoResolution resolveCoordinates(TripInput trip, PlanItem item) {
        if (item == null || hasCoordinates(item)) {
            return new GeoResolution(item, null);
        }
        if (data == null || !data.supportsNetworkRules()) {
            return new GeoResolution(item, null);
        }
        PoiLookup lookup = data.poiLookupOf(trip, item);
        if (lookup == null || !lookup.supported()) {
            return new GeoResolution(item, null);
        }
        if (lookup.failed()) {
            return new GeoResolution(item, lookup.failure());
        }
        for (PoiCandidate candidate : lookup.candidates()) {
            if (candidate != null && candidate.lng() != null && candidate.lat() != null) {
                return new GeoResolution(
                        withCoordinates(item, candidate.lng(), candidate.lat()), null);
            }
        }
        return new GeoResolution(item, null);
    }

    private static boolean hasCoordinates(PlanItem item) {
        return item != null && item.lng() != null && item.lat() != null;
    }

    private static PlanItem withCoordinates(PlanItem item, Double lng, Double lat) {
        return new PlanItem(
                item.itemId(),
                item.orderNo(),
                item.amapPoiId(),
                item.poiName(),
                lng,
                lat,
                item.categoryRuleKey(),
                item.poiType(),
                item.poiTypecode(),
                item.durationMin(),
                item.durationSource(),
                item.environment(),
                item.requestedStartTime(),
                item.declaredCommuteMin(),
                item.bufferMin(),
                item.transportMode(),
                item.fixedBooking(),
                item.mustVisit(),
                item.tags());
    }

    private record GeoResolution(PlanItem item, UnknownReason failure) {
    }

    /**
     * 解析单个行程项的游览时长与环境。
     *
     * <p>优先级：知识库覆盖 → 类别规则 → 项快照 → 兜底。未命中类别规则时
     * {@code matched=false}，由调用方产生 UNKNOWN_CATEGORY。
     */
    public ResolvedCategory resolveCategory(PlanItem item) {
        PoiKnowledge knowledge = data.knowledgeOf(item);
        String key = knowledge != null && hasText(knowledge.categoryRuleKey())
                ? knowledge.categoryRuleKey()
                : item.categoryRuleKey();
        CategoryRule rule = matchCategory(data.categoryRules(), key, item.poiType(), item.poiTypecode());
        if (rule != null && (!hasText(rule.amapTypePattern()) || "unknown_fallback".equals(rule.ruleKey()))) {
            rule = null;
        }
        boolean matched = rule != null;

        int duration;
        if (knowledge != null && knowledge.durationOverrideMin() != null) {
            duration = Math.max(0, knowledge.durationOverrideMin());
        } else if (rule != null && rule.durationMin() != null) {
            duration = Math.max(0, rule.durationMin());
        } else if (item.durationMin() != null) {
            duration = Math.max(0, item.durationMin());
        } else {
            duration = config.fallbackDurationMin();
        }

        String environment = firstText(
                knowledge == null ? null : knowledge.environmentOverride(),
                rule == null ? null : rule.environment(),
                item.environment(),
                ResolvedCategory.ENVIRONMENT_UNKNOWN);
        String source = matched ? ResolvedCategory.SOURCE_CATEGORY_RULE : ResolvedCategory.SOURCE_FALLBACK;
        return new ResolvedCategory(
                rule == null ? null : rule.id(),
                rule == null ? null : rule.ruleKey(),
                duration,
                environment,
                source,
                matched);
    }

    /**
     * 类别规则匹配；{@code ruleKey} 命中时优先按类别键，否则按高德 type/typecode。
     */
    public static CategoryRule matchCategory(List<CategoryRule> rules, String ruleKey,
                                             String type, String typecode) {
        if (rules == null || rules.isEmpty()) {
            return null;
        }
        if (hasText(ruleKey)) {
            for (CategoryRule rule : rules) {
                if (ruleKey.equals(rule.ruleKey())) {
                    return rule;
                }
            }
        }
        CategoryRule best = null;
        String bestToken = null;
        for (CategoryRule rule : rules) {
            String token = matchingToken(rule.amapTypePattern(), type, typecode);
            if (token == null) {
                continue;
            }
            if (best == null || isBetter(rule, token, best, bestToken)) {
                best = rule;
                bestToken = token;
            }
        }
        return best;
    }

    /** 返回模式中命中的最长匹配项；未命中返回 null。 */
    static String matchingToken(String pattern, String type, String typecode) {
        if (!hasText(pattern)) {
            return null;
        }
        String best = null;
        for (String raw : pattern.split("\\|")) {
            String token = raw.trim();
            if (token.isEmpty() || (best != null && token.length() <= best.length())) {
                continue;
            }
            boolean matched = token.matches("\\d+")
                    ? hasText(typecode) && typecode.startsWith(token)
                    : hasText(type) && type.contains(token);
            if (matched) {
                best = token;
            }
        }
        return best;
    }

    private static boolean isBetter(CategoryRule candidate, String candidateToken,
                                    CategoryRule current, String currentToken) {
        int candidatePriority = candidate.priority() == null ? 0 : candidate.priority();
        int currentPriority = current.priority() == null ? 0 : current.priority();
        if (candidatePriority != currentPriority) {
            return candidatePriority > currentPriority;
        }
        if (candidateToken.length() != currentToken.length()) {
            return candidateToken.length() > currentToken.length();
        }
        long candidateId = candidate.id() == null ? Long.MAX_VALUE : candidate.id();
        long currentId = current.id() == null ? Long.MAX_VALUE : current.id();
        return candidateId < currentId;
    }

    private Finding unknownCategory(DayPlan day, PlanItem item, ResolvedCategory category) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("reason", "UNKNOWN_CATEGORY");
        evidence.put("poiName", item.poiName());
        putIfPresent(evidence, "amapPoiId", item.amapPoiId());
        putIfPresent(evidence, "poiType", item.poiType());
        putIfPresent(evidence, "poiTypecode", item.poiTypecode());
        evidence.put("fallbackDurationMin", category.durationMin());
        return new Finding(
                new ItemRef(day.dayNo(), item.orderNo()),
                RuleCode.UNKNOWN_CATEGORY,
                config.ruleVersion(),
                FindingLevel.WARN,
                evidence,
                "「" + (item.poiName() == null || item.poiName().isBlank() ? "该 POI" : item.poiName())
                        + "」未匹配到类别规则，使用兜底时长 " + category.durationMin()
                        + " 分钟：请补充类别规则或人工知识库后重新校验",
                2,
                false,
                category.durationSource());
    }

    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (hasText(value)) {
            target.put(key, value);
        }
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (hasText(value)) {
                return value;
            }
        }
        return ResolvedCategory.ENVIRONMENT_UNKNOWN;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
