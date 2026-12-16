package com.journey.domain.validation.repair;

import com.journey.domain.enums.ActionCode;
import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.analysis.DetourIndexAnalyzer;
import com.journey.domain.validation.analysis.GeoPoint;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ResolvedCategory;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.rule.R1Rule;
import com.journey.domain.validation.util.NameUtil;
import com.journey.domain.validation.util.SimilarityMatcher;
import com.journey.domain.validation.util.TimeUtil;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 修正规划器：按 M5 优先级为四类自动动作生成并尝试候选动作。
 *
 * <p>优先级：REPLACE_POI(1) → MOVE_TO_OPEN(2) → REOPTIMIZE_ROUTE(4) → DELETE_ITEM(5)；
 * 每类动作每轮最多执行一次。前置条件不满足时不执行、降级为建议（accepted=false）。
 *
 * <p>四动作前置条件：
 * <ul>
 *   <li>REPLACE_POI：目标为 R1.1 FAIL；不可替换固定预约项；候选来自 B 候选库 + R1.1 Top3，
 *       须通过 R1.1/R1.2；替换后当天不新增 R2.2/R2.3/R2.4 fail；</li>
 *   <li>MOVE_TO_OPEN：目标为 R2.3 FAIL；不可移动固定预约项；同天移入开放段（设置
 *       requestedStartTime 至开放段起点）或与相邻日项目交换；只允许相邻两天、不改天数；
 *       受影响天重算后不新增任何 (规则, 天) fail；</li>
 *   <li>REOPTIMIZE_ROUTE：目标为 R3.1 WARN；2-opt 重排当天顺序，首点与 fixed_booking 锚定；</li>
 *   <li>DELETE_ITEM：目标为 R2.4 FAIL；删除当天偏好权重最低的非 fixed_booking、非 must_visit 项，
 *       删除后当天至少保留 1 项。</li>
 * </ul>
 */
public final class RepairPlanner implements RepairActionPlanner {

    public static final List<ActionCode> MVP_PRIORITY = List.of(
            ActionCode.REPLACE_POI,
            ActionCode.MOVE_TO_OPEN,
            ActionCode.REOPTIMIZE_ROUTE,
            ActionCode.DELETE_ITEM);

    private static final Set<RuleCode> REPLACE_GUARDED_RULES =
            EnumSet.of(RuleCode.R2_2, RuleCode.R2_3, RuleCode.R2_4);

    private final EngineConfig config;
    private final RuleDataProvider data;
    private final RepairCandidateSource candidateSource;
    private final IncrementalRevalidator revalidator;
    private final DetourIndexAnalyzer detourAnalyzer = new DetourIndexAnalyzer();

    public RepairPlanner(EngineConfig config,
                         RuleDataProvider data,
                         RepairCandidateSource candidateSource,
                         IncrementalRevalidator revalidator) {
        this.config = config == null ? EngineConfig.defaults() : config;
        this.data = Objects.requireNonNull(data, "data");
        this.candidateSource = candidateSource == null ? RepairCandidateSource.empty() : candidateSource;
        this.revalidator = revalidator == null ? new IncrementalRevalidator(this.config, data) : revalidator;
    }

    /**
     * 为指定动作类型规划一次尝试；无目标或候选均已处理时返回 {@link Optional#empty()}。
     */
    @Override
    public Optional<PlannedAttempt> plan(ActionCode actionCode,
                                         TripInput trip,
                                         List<Finding> findings,
                                         Set<String> rejectedSignatures) {
        if (actionCode == null || trip == null) {
            return Optional.empty();
        }
        List<Finding> safeFindings = findings == null ? List.of() : findings;
        Set<String> rejected = rejectedSignatures == null ? Set.of() : rejectedSignatures;
        return switch (actionCode) {
            case REPLACE_POI -> planReplace(trip, safeFindings, rejected);
            case MOVE_TO_OPEN -> planMoveToOpen(trip, safeFindings, rejected);
            case REOPTIMIZE_ROUTE -> planReoptimize(trip, safeFindings, rejected);
            case DELETE_ITEM -> planDelete(trip, safeFindings, rejected);
            default -> Optional.empty();
        };
    }

    // ------------------------------------------------------------ REPLACE_POI

    private Optional<PlannedAttempt> planReplace(TripInput trip, List<Finding> findings, Set<String> rejected) {
        for (Finding target : findingsOf(findings, RuleCode.R1_1, FindingLevel.FAIL)) {
            ItemRef ref = target.itemRef();
            if (ref == null || ref.dayNo() == null || ref.orderNo() == null) {
                continue;
            }
            DayPlan day = dayOf(trip, ref.dayNo());
            PlanItem item = day == null ? null : itemAt(day, ref.orderNo());
            if (day == null || item == null) {
                continue;
            }
            String suggestionSig = "REPLACE_POI:" + ref.dayNo() + ":" + ref.orderNo() + ":suggestion";
            if (rejected.contains(suggestionSig)) {
                continue;
            }
            if (Boolean.TRUE.equals(item.fixedBooking())) {
                return Optional.of(PlannedAttempt.suggestion(
                        ActionCode.REPLACE_POI, ref, item.itemId(), suggestionSig,
                        "固定预约项不可替换，降级为建议"));
            }
            String lastFailure = null;
            String originalCategory = knownCategoryKey(item);
            for (RepairCandidate candidate : collectCandidates(trip, item, target)) {
                if (candidate == null || !candidate.replaceable()
                        || candidate.poiName() == null || candidate.poiName().isBlank()
                        || samePoi(item, candidate)) {
                    continue;
                }
                String sig = "REPLACE_POI:" + ref.dayNo() + ":" + ref.orderNo() + ":"
                        + candidateKey(candidate);
                if (rejected.contains(sig)) {
                    continue;
                }
                if (originalCategory != null && candidate.categoryRuleKey() != null
                        && !candidate.categoryRuleKey().isBlank()
                        && !originalCategory.equals(candidate.categoryRuleKey().trim())) {
                    lastFailure = "候选与目标 POI 类别不一致";
                    continue;
                }
                if (!candidatePassesR11R12(trip, item, candidate)) {
                    lastFailure = "候选未通过 R1.1/R1.2";
                    continue;
                }
                PlanItem replaced = replacePoi(item, candidate);
                DayPlan newDay = replaceDayItem(day, ref.orderNo(), replaced);
                TripInput newTrip = withDay(trip, newDay);
                IncrementalRevalidator.RevalidationOutcome reval =
                        revalidator.revalidate(newTrip, findings, Set.of(ref.dayNo()));
                if (!noNewRuleFailOnDays(findings, reval.findings(), Set.of(ref.dayNo()), REPLACE_GUARDED_RULES)) {
                    lastFailure = "替换后当天新增 R2.2/R2.3/R2.4 fail";
                    continue;
                }
                String reason = item.poiName() + " → " + candidate.poiName()
                        + "（相似度 " + String.format(Locale.ROOT, "%.2f",
                        SimilarityMatcher.similarity(item.poiName(), candidate.poiName())) + "）";
                return Optional.of(PlannedAttempt.executable(
                        ActionCode.REPLACE_POI, ref, item.itemId(), sig, reason, newTrip, reval.findings()));
            }
            return Optional.of(PlannedAttempt.suggestion(
                    ActionCode.REPLACE_POI, ref, item.itemId(), suggestionSig,
                    lastFailure == null
                            ? "未找到可自动替换的候选，降级为建议"
                            : lastFailure + "，降级为建议"));
        }
        return Optional.empty();
    }

    private List<RepairCandidate> collectCandidates(TripInput trip, PlanItem item, Finding r11Finding) {
        List<RepairCandidate> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RepairCandidate candidate : candidateSource.candidatesFor(item)) {
            if (candidate != null && seen.add(candidateKey(candidate))) {
                result.add(candidate);
            }
        }
        // R1.1 Top3 证据作为补充候选来源（需联网数据源解析坐标等详情）
        Object top = r11Finding.evidence() == null ? null : r11Finding.evidence().get("topCandidates");
        if (top instanceof List<?> list && data.supportsNetworkRules()) {
            for (Object node : list) {
                if (!(node instanceof Map<?, ?> map)) {
                    continue;
                }
                String amapPoiId = text(map.get("amapPoiId"));
                String name = text(map.get("name"));
                if ((amapPoiId == null || amapPoiId.isBlank()) && (name == null || name.isBlank())) {
                    continue;
                }
                PlanItem probe = new PlanItem(null, item.orderNo(), amapPoiId, name, null, null,
                        null, null, null, null, null, null, item.requestedStartTime(), null, null,
                        item.transportMode(), null, null, List.of());
                PoiLookup lookup = data.poiLookupOf(trip, probe);
                if (lookup == null || !lookup.supported() || lookup.failed()) {
                    continue;
                }
                PoiCandidate resolved = pickResolved(lookup.candidates(), amapPoiId, name);
                if (resolved == null || resolved.lng() == null || resolved.lat() == null) {
                    continue;
                }
                RepairCandidate candidate = new RepairCandidate(
                        resolved.amapPoiId(),
                        resolved.name() == null ? name : resolved.name(),
                        firstText(resolved.cityName(), resolved.provinceName()),
                        null,
                        resolved.type(),
                        resolved.typecode(),
                        resolved.lng(),
                        resolved.lat(),
                        null,
                        null,
                        List.of(),
                        true,
                        false);
                if (seen.add(candidateKey(candidate))) {
                    result.add(candidate);
                }
            }
        }
        return result;
    }

    private static PoiCandidate pickResolved(List<PoiCandidate> candidates, String amapPoiId, String name) {
        if (candidates == null) {
            return null;
        }
        for (PoiCandidate candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            if (amapPoiId != null && !amapPoiId.isBlank() && amapPoiId.equals(candidate.amapPoiId())) {
                return candidate;
            }
            if (amapPoiId == null && name != null && name.equals(candidate.name())) {
                return candidate;
            }
        }
        return null;
    }

    private boolean candidatePassesR11R12(TripInput trip, PlanItem original, RepairCandidate candidate) {
        if (!candidate.replaceable()) {
            return false;
        }
        if (!config.ruleR11Enabled() && !config.ruleR12Enabled()) {
            return true;
        }
        if (!data.supportsNetworkRules()) {
            return candidate.preverified();
        }
        PlanItem probeItem = replacePoi(original, candidate);
        DayPlan probeDay = new DayPlan(1, null, null, List.of(probeItem));
        TripInput probeTrip = new TripInput(
                trip.tripId(), trip.destinationCity(), trip.pace(), trip.budgetMin(), trip.budgetMax(),
                trip.tags(), trip.origin(), trip.transportMode(), List.of(probeDay));
        List<Finding> probeFindings = new R1Rule(config).validate(probeTrip, data);
        boolean r11Pass = !config.ruleR11Enabled();
        boolean r12Pass = !config.ruleR12Enabled();
        boolean r11Seen = false;
        boolean r12Seen = false;
        for (Finding finding : probeFindings) {
            if (finding.ruleCode() == RuleCode.R1_1) {
                r11Seen = true;
                r11Pass = finding.level() == FindingLevel.PASS;
            } else if (finding.ruleCode() == RuleCode.R1_2) {
                r12Seen = true;
                r12Pass = finding.level() == FindingLevel.PASS;
            }
        }
        if (config.ruleR11Enabled()) {
            if (!r11Seen) {
                return candidate.preverified();
            }
            if (!r11Pass) {
                return false;
            }
        }
        if (config.ruleR12Enabled()) {
            if (!r12Seen) {
                return candidate.preverified();
            }
            if (!r12Pass) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------ MOVE_TO_OPEN

    private Optional<PlannedAttempt> planMoveToOpen(TripInput trip, List<Finding> findings, Set<String> rejected) {
        for (Finding target : findingsOf(findings, RuleCode.R2_3, FindingLevel.FAIL)) {
            ItemRef ref = target.itemRef();
            if (ref == null || ref.dayNo() == null || ref.orderNo() == null) {
                continue;
            }
            DayPlan day = dayOf(trip, ref.dayNo());
            PlanItem item = day == null ? null : itemAt(day, ref.orderNo());
            if (day == null || item == null) {
                continue;
            }
            String suggestionSig = "MOVE_TO_OPEN:" + ref.dayNo() + ":" + ref.orderNo() + ":suggestion";
            if (rejected.contains(suggestionSig)) {
                continue;
            }
            if (Boolean.TRUE.equals(item.fixedBooking())) {
                return Optional.of(PlannedAttempt.suggestion(
                        ActionCode.MOVE_TO_OPEN, ref, item.itemId(), suggestionSig,
                        "固定预约项不可移动，降级为建议"));
            }
            String lastFailure = null;

            // 1) 同天移入开放段：把 requestedStartTime 后移到开放段起点
            Optional<LocalTime> openStart = findOpenStartShift(target, item);
            if (openStart.isPresent()) {
                String sig = "MOVE_TO_OPEN:" + ref.dayNo() + ":" + ref.orderNo()
                        + ":shift:" + TimeUtil.formatHm(openStart.get());
                if (!rejected.contains(sig)) {
                    PlanItem shifted = withRequestedStartTime(item, openStart.get());
                    DayPlan newDay = replaceDayItem(day, ref.orderNo(), shifted);
                    TripInput newTrip = withDay(trip, newDay);
                    IncrementalRevalidator.RevalidationOutcome reval =
                            revalidator.revalidate(newTrip, findings, Set.of(ref.dayNo()));
                    if (noNewRuleFailOnDays(findings, reval.findings(), Set.of(ref.dayNo()), Set.of())) {
                        return Optional.of(PlannedAttempt.executable(
                                ActionCode.MOVE_TO_OPEN, ref, item.itemId(), sig,
                                "移至 " + TimeUtil.formatHm(openStart.get()) + " 开放段",
                                newTrip, reval.findings()));
                    }
                    lastFailure = "移至开放段后当天新增 fail";
                }
            }

            // 2) 与相邻日项目交换（仅相邻两天、不改天数、不动固定预约项）
            for (int otherDayNo : adjacentDays(trip, ref.dayNo())) {
                DayPlan otherDay = dayOf(trip, otherDayNo);
                if (otherDay == null) {
                    continue;
                }
                for (PlanItem other : sortedItems(otherDay)) {
                    Integer otherOrder = other.orderNo();
                    if (otherOrder == null || Boolean.TRUE.equals(other.fixedBooking())) {
                        continue;
                    }
                    String sig = "MOVE_TO_OPEN:" + ref.dayNo() + ":" + ref.orderNo()
                            + ":swap:" + otherDayNo + ":" + otherOrder;
                    if (rejected.contains(sig)) {
                        continue;
                    }
                    PlanItem targetAtOther = withOrderNo(item, otherOrder);
                    PlanItem otherAtTarget = withOrderNo(other, ref.orderNo());
                    List<PlanItem> targetItems = replaceList(sortedItems(day), ref.orderNo(), otherAtTarget);
                    List<PlanItem> otherItems = replaceList(sortedItems(otherDay), otherOrder, targetAtOther);
                    List<DayPlan> newDays = new ArrayList<>(trip.days().size());
                    for (DayPlan existing : trip.days()) {
                        if (Objects.equals(existing.dayNo(), ref.dayNo())) {
                            newDays.add(new DayPlan(existing.dayNo(), existing.date(),
                                    existing.dayStartTime(), targetItems));
                        } else if (Objects.equals(existing.dayNo(), otherDayNo)) {
                            newDays.add(new DayPlan(existing.dayNo(), existing.date(),
                                    existing.dayStartTime(), otherItems));
                        } else {
                            newDays.add(existing);
                        }
                    }
                    TripInput newTrip = withDays(trip, newDays);
                    Set<Integer> affected = Set.of(ref.dayNo(), otherDayNo);
                    IncrementalRevalidator.RevalidationOutcome reval =
                            revalidator.revalidate(newTrip, findings, affected);
                    if (noNewRuleFailOnDays(findings, reval.findings(), affected, Set.of())) {
                        return Optional.of(PlannedAttempt.executable(
                                ActionCode.MOVE_TO_OPEN, ref, item.itemId(), sig,
                                "与第 " + otherDayNo + " 天第 " + otherOrder + " 项交换",
                                newTrip, reval.findings()));
                    }
                    lastFailure = "与相邻日交换后新增 fail";
                }
            }

            return Optional.of(PlannedAttempt.suggestion(
                    ActionCode.MOVE_TO_OPEN, ref, item.itemId(), suggestionSig,
                    lastFailure == null
                            ? "无法移入开放时段或与相邻日交换，降级为建议"
                            : lastFailure + "，降级为建议"));
        }
        return Optional.empty();
    }

    /**
     * 同天移入开放段：仅当当前计划开始早于开放段起点、且整段游览能落入该段时可行。
     */
    private Optional<LocalTime> findOpenStartShift(Finding finding, PlanItem item) {
        Map<String, Object> evidence = finding.evidence();
        if (evidence == null || Boolean.TRUE.equals(evidence.get("closed"))) {
            return Optional.empty();
        }
        Integer startMin = parseMinutes(text(evidence.get("start")));
        Integer endMin = parseMinutes(text(evidence.get("end")));
        if (startMin == null || endMin == null || endMin <= startMin) {
            return Optional.empty();
        }
        int duration = endMin - startMin;
        Object segmentsNode = evidence.get("openSegments");
        if (!(segmentsNode instanceof List<?> segments)) {
            return Optional.empty();
        }
        for (Object node : segments) {
            if (!(node instanceof Map<?, ?> segment)) {
                continue;
            }
            Integer open = parseMinutes(text(segment.get("openTime")));
            Integer close = parseMinutes(text(segment.get("closeTime")));
            Integer lastEntry = parseMinutes(text(segment.get("lastEntryTime")));
            if (open == null || close == null) {
                continue;
            }
            if (lastEntry == null) {
                lastEntry = close;
            }
            if (startMin >= open || open >= 24 * 60) {
                continue;
            }
            if (open + duration <= close && open <= lastEntry) {
                return Optional.of(TimeUtil.toLocalTime(open));
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------ REOPTIMIZE_ROUTE

    private Optional<PlannedAttempt> planReoptimize(TripInput trip, List<Finding> findings, Set<String> rejected) {
        for (Finding target : findingsOf(findings, RuleCode.R3_1, FindingLevel.WARN)) {
            ItemRef ref = target.itemRef();
            if (ref == null || ref.dayNo() == null) {
                continue;
            }
            DayPlan day = dayOf(trip, ref.dayNo());
            if (day == null) {
                continue;
            }
            String suggestionSig = "REOPTIMIZE_ROUTE:" + ref.dayNo() + ":suggestion";
            if (rejected.contains(suggestionSig)) {
                continue;
            }
            List<PlanItem> items = sortedItems(day);
            if (items.size() <= 2) {
                continue;
            }
            List<GeoPoint> points = new ArrayList<>(items.size());
            boolean missingCoords = false;
            for (PlanItem item : items) {
                if (item.lng() == null || item.lat() == null) {
                    missingCoords = true;
                    break;
                }
                points.add(new GeoPoint(item.lng(), item.lat()));
            }
            if (missingCoords) {
                return Optional.of(PlannedAttempt.suggestion(
                        ActionCode.REOPTIMIZE_ROUTE, new ItemRef(ref.dayNo(), 0), null,
                        suggestionSig, "当天存在缺坐标项，无法重排，降级为建议"));
            }
            Set<Integer> locked = new LinkedHashSet<>();
            locked.add(0);
            for (int i = 0; i < items.size(); i++) {
                if (Boolean.TRUE.equals(items.get(i).fixedBooking())) {
                    locked.add(i);
                }
            }
            int[] order = detourAnalyzer.optimizedOrder(points, locked);
            boolean changed = false;
            for (int i = 0; i < order.length; i++) {
                if (order[i] != i) {
                    changed = true;
                    break;
                }
            }
            if (!changed) {
                return Optional.of(PlannedAttempt.suggestion(
                        ActionCode.REOPTIMIZE_ROUTE, new ItemRef(ref.dayNo(), 0), null,
                        suggestionSig, "当天顺序已达 2-opt 局部最优，降级为建议"));
            }
            List<PlanItem> reordered = new ArrayList<>(items.size());
            for (int pos = 0; pos < order.length; pos++) {
                reordered.add(withOrderNo(items.get(order[pos]), pos + 1));
            }
            String sig = "REOPTIMIZE_ROUTE:" + ref.dayNo() + ":" + orderSignature(reordered);
            if (rejected.contains(sig)) {
                continue;
            }
            DayPlan newDay = new DayPlan(day.dayNo(), day.date(), day.dayStartTime(), reordered);
            TripInput newTrip = withDay(trip, newDay);
            IncrementalRevalidator.RevalidationOutcome reval =
                    revalidator.revalidate(newTrip, findings, Set.of(ref.dayNo()));
            StringBuilder reason = new StringBuilder("第 ").append(ref.dayNo())
                    .append(" 天 2-opt 重排（首点锁定").append(items.get(0).poiName());
            if (locked.size() > 1) {
                reason.append("，固定预约锚定");
            }
            reason.append("）");
            return Optional.of(PlannedAttempt.executable(
                    ActionCode.REOPTIMIZE_ROUTE, new ItemRef(ref.dayNo(), 0), null, sig,
                    reason.toString(), newTrip, reval.findings()));
        }
        return Optional.empty();
    }

    private static String orderSignature(List<PlanItem> items) {
        StringBuilder sb = new StringBuilder();
        for (PlanItem item : items) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            String key = item.amapPoiId();
            if (key == null || key.isBlank()) {
                key = item.poiName();
            }
            if (key == null) {
                key = "?";
            }
            sb.append(key).append('#').append(item.orderNo());
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ DELETE_ITEM

    private Optional<PlannedAttempt> planDelete(TripInput trip, List<Finding> findings, Set<String> rejected) {
        for (Finding target : findingsOf(findings, RuleCode.R2_4, FindingLevel.FAIL)) {
            ItemRef ref = target.itemRef();
            if (ref == null || ref.dayNo() == null) {
                continue;
            }
            DayPlan day = dayOf(trip, ref.dayNo());
            if (day == null) {
                continue;
            }
            String suggestionSig = "DELETE_ITEM:" + ref.dayNo() + ":suggestion";
            if (rejected.contains(suggestionSig)) {
                continue;
            }
            List<PlanItem> items = sortedItems(day);
            if (items.size() <= 1) {
                return Optional.of(PlannedAttempt.suggestion(
                        ActionCode.DELETE_ITEM, new ItemRef(ref.dayNo(), 0), null,
                        suggestionSig, "删除后当天将少于 1 项，降级为建议"));
            }
            List<PlanItem> eligible = new ArrayList<>();
            for (PlanItem item : items) {
                if (!Boolean.TRUE.equals(item.fixedBooking())
                        && !Boolean.TRUE.equals(item.mustVisit())) {
                    eligible.add(item);
                }
            }
            if (eligible.isEmpty()) {
                return Optional.of(PlannedAttempt.suggestion(
                        ActionCode.DELETE_ITEM, new ItemRef(ref.dayNo(), 0), null,
                        suggestionSig, "当天无可删除的非固定、非必去项，降级为建议"));
            }
            eligible.sort(Comparator
                    .comparingInt((PlanItem item) -> preferenceWeight(trip, item))
                    .thenComparing(item -> item.orderNo() == null ? -1 : item.orderNo(),
                            Comparator.reverseOrder()));
            for (PlanItem victim : eligible) {
                String sig = "DELETE_ITEM:" + ref.dayNo() + ":"
                        + (victim.orderNo() == null ? "-" : victim.orderNo())
                        + ":" + itemKey(victim);
                if (rejected.contains(sig)) {
                    continue;
                }
                List<PlanItem> remaining = new ArrayList<>();
                for (PlanItem item : items) {
                    if (!Objects.equals(item.orderNo(), victim.orderNo())) {
                        remaining.add(item);
                    }
                }
                List<PlanItem> renumbered = new ArrayList<>(remaining.size());
                for (int i = 0; i < remaining.size(); i++) {
                    renumbered.add(withOrderNo(remaining.get(i), i + 1));
                }
                DayPlan newDay = new DayPlan(day.dayNo(), day.date(), day.dayStartTime(), renumbered);
                TripInput newTrip = withDay(trip, newDay);
                IncrementalRevalidator.RevalidationOutcome reval =
                        revalidator.revalidate(newTrip, findings, Set.of(ref.dayNo()));
                int victimOrder = victim.orderNo() == null ? 0 : victim.orderNo();
                String reason = "删除 " + victim.poiName() + "（非固定·非必去）";
                return Optional.of(PlannedAttempt.executable(
                        ActionCode.DELETE_ITEM, new ItemRef(ref.dayNo(), victimOrder),
                        victim.itemId(), sig, reason, newTrip, reval.findings()));
            }
        }
        return Optional.empty();
    }

    private int preferenceWeight(TripInput trip, PlanItem item) {
        if (trip.tags() == null || trip.tags().isEmpty()) {
            return 0;
        }
        Set<String> preferences = new HashSet<>();
        for (String tag : trip.tags()) {
            String normalized = NameUtil.normalize(tag);
            if (!normalized.isEmpty()) {
                preferences.add(normalized);
            }
        }
        if (preferences.isEmpty()) {
            return 0;
        }
        int hits = 0;
        Set<String> itemTags = data.tagsOf(item);
        if (itemTags != null) {
            for (String tag : itemTags) {
                if (preferences.contains(NameUtil.normalize(tag))) {
                    hits++;
                }
            }
        }
        return hits;
    }

    // ------------------------------------------------------------ 前置条件 / 查找 / 复制工具

    private static boolean noNewRuleFailOnDays(List<Finding> before, List<Finding> after,
                                               Set<Integer> affectedDays, Set<RuleCode> rules) {
        Map<String, Integer> beforeCounts = failCounts(before, affectedDays, rules);
        Map<String, Integer> afterCounts = failCounts(after, affectedDays, rules);
        for (Map.Entry<String, Integer> entry : afterCounts.entrySet()) {
            if (entry.getValue() > beforeCounts.getOrDefault(entry.getKey(), 0)) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Integer> failCounts(List<Finding> findings, Set<Integer> days,
                                                   Set<RuleCode> rules) {
        Map<String, Integer> counts = new java.util.HashMap<>();
        if (findings == null) {
            return counts;
        }
        for (Finding finding : findings) {
            if (finding == null || finding.level() != FindingLevel.FAIL) {
                continue;
            }
            if (rules != null && !rules.isEmpty() && !rules.contains(finding.ruleCode())) {
                continue;
            }
            ItemRef ref = finding.itemRef();
            if (ref == null || ref.dayNo() == null || !days.contains(ref.dayNo())) {
                continue;
            }
            String key = (finding.ruleCode() == null ? "" : finding.ruleCode().name())
                    + "|" + ref.dayNo();
            counts.merge(key, 1, Integer::sum);
        }
        return counts;
    }

    private static List<Finding> findingsOf(List<Finding> findings, RuleCode ruleCode,
                                            FindingLevel level) {
        List<Finding> result = new ArrayList<>();
        if (findings != null) {
            for (Finding finding : findings) {
                if (finding != null && finding.ruleCode() == ruleCode && finding.level() == level) {
                    result.add(finding);
                }
            }
        }
        result.sort(Comparator
                .comparing((Finding f) -> dayNoOf(f), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(f -> orderNoOf(f), Comparator.nullsLast(Comparator.naturalOrder())));
        return result;
    }

    private static Integer dayNoOf(Finding finding) {
        return finding.itemRef() == null ? null : finding.itemRef().dayNo();
    }

    private static Integer orderNoOf(Finding finding) {
        return finding.itemRef() == null ? null : finding.itemRef().orderNo();
    }

    private static DayPlan dayOf(TripInput trip, int dayNo) {
        if (trip == null || trip.days() == null) {
            return null;
        }
        for (DayPlan day : trip.days()) {
            if (day != null && day.dayNo() != null && day.dayNo() == dayNo) {
                return day;
            }
        }
        return null;
    }

    private static PlanItem itemAt(DayPlan day, int orderNo) {
        if (day == null || day.items() == null) {
            return null;
        }
        for (PlanItem item : day.items()) {
            if (item != null && item.orderNo() != null && item.orderNo() == orderNo) {
                return item;
            }
        }
        return null;
    }

    private static List<Integer> adjacentDays(TripInput trip, int dayNo) {
        List<Integer> result = new ArrayList<>();
        if (trip == null || trip.days() == null) {
            return result;
        }
        for (DayPlan day : trip.days()) {
            if (day == null || day.dayNo() == null) {
                continue;
            }
            int candidate = day.dayNo();
            if (Math.abs(candidate - dayNo) == 1) {
                result.add(candidate);
            }
        }
        result.sort(Comparator.naturalOrder());
        return result;
    }

    private static List<PlanItem> sortedItems(DayPlan day) {
        List<PlanItem> result = new ArrayList<>(day.items());
        result.sort(Comparator.comparingInt(item ->
                item.orderNo() == null ? Integer.MAX_VALUE : item.orderNo()));
        return result;
    }

    private static List<PlanItem> replaceList(List<PlanItem> items, int orderNo, PlanItem replacement) {
        List<PlanItem> result = new ArrayList<>(items.size());
        for (PlanItem item : items) {
            if (item.orderNo() != null && item.orderNo() == orderNo) {
                result.add(replacement);
            } else {
                result.add(item);
            }
        }
        return List.copyOf(result);
    }

    private static DayPlan replaceDayItem(DayPlan day, int orderNo, PlanItem replacement) {
        return new DayPlan(day.dayNo(), day.date(), day.dayStartTime(),
                replaceList(sortedItems(day), orderNo, replacement));
    }

    private static TripInput withDay(TripInput trip, DayPlan replacement) {
        List<DayPlan> days = new ArrayList<>(trip.days().size());
        for (DayPlan day : trip.days()) {
            if (Objects.equals(day.dayNo(), replacement.dayNo())) {
                days.add(replacement);
            } else {
                days.add(day);
            }
        }
        return withDays(trip, days);
    }

    private static TripInput withDays(TripInput trip, List<DayPlan> days) {
        return new TripInput(
                trip.tripId(),
                trip.destinationCity(),
                trip.pace(),
                trip.budgetMin(),
                trip.budgetMax(),
                trip.tags(),
                trip.origin(),
                trip.transportMode(),
                List.copyOf(days));
    }

    private static PlanItem withOrderNo(PlanItem item, int orderNo) {
        return new PlanItem(
                item.itemId(), orderNo, item.amapPoiId(), item.poiName(), item.lng(), item.lat(),
                item.categoryRuleKey(), item.poiType(), item.poiTypecode(), item.durationMin(),
                item.durationSource(), item.environment(), item.requestedStartTime(),
                item.declaredCommuteMin(), item.bufferMin(), item.transportMode(),
                item.fixedBooking(), item.mustVisit(), item.tags());
    }

    private static PlanItem withRequestedStartTime(PlanItem item, LocalTime requestedStartTime) {
        return new PlanItem(
                item.itemId(), item.orderNo(), item.amapPoiId(), item.poiName(), item.lng(), item.lat(),
                item.categoryRuleKey(), item.poiType(), item.poiTypecode(), item.durationMin(),
                item.durationSource(), item.environment(), requestedStartTime,
                item.declaredCommuteMin(), item.bufferMin(), item.transportMode(),
                item.fixedBooking(), item.mustVisit(), item.tags());
    }

    private static PlanItem replacePoi(PlanItem item, RepairCandidate candidate) {
        String durationSource = item.durationSource();
        if (candidate.durationMin() != null) {
            durationSource = candidate.categoryRuleKey() != null
                    && !candidate.categoryRuleKey().isBlank()
                    ? ResolvedCategory.SOURCE_CATEGORY_RULE
                    : ResolvedCategory.SOURCE_FALLBACK;
        }
        return new PlanItem(
                item.itemId(),
                item.orderNo(),
                candidate.amapPoiId(),
                candidate.poiName(),
                candidate.lng(),
                candidate.lat(),
                candidate.categoryRuleKey() != null ? candidate.categoryRuleKey() : item.categoryRuleKey(),
                candidate.poiType(),
                candidate.poiTypecode(),
                candidate.durationMin() != null ? candidate.durationMin() : item.durationMin(),
                durationSource,
                candidate.environment() != null ? candidate.environment() : item.environment(),
                item.requestedStartTime(),
                item.declaredCommuteMin(),
                item.bufferMin(),
                item.transportMode(),
                item.fixedBooking(),
                item.mustVisit(),
                candidate.tags());
    }

    /**
     * 目标 POI 的已知类别键：知识库优先，其次项快照；两者都没有时返回 null。
     *
     * <p>REPLACE_POI 的同类前提由此参与防呆：已知类别不同的候选跳过；
     * 类别未知的候选（如 R1.1 Top3 在线候选）保留既有行为，由报告快照重算兜底。
     */
    private String knownCategoryKey(PlanItem item) {
        PoiKnowledge knowledge = data.knowledgeOf(item);
        if (knowledge != null && knowledge.categoryRuleKey() != null
                && !knowledge.categoryRuleKey().isBlank()) {
            return knowledge.categoryRuleKey().trim();
        }
        if (item.categoryRuleKey() != null && !item.categoryRuleKey().isBlank()) {
            return item.categoryRuleKey().trim();
        }
        return null;
    }

    private static boolean samePoi(PlanItem item, RepairCandidate candidate) {
        return item.amapPoiId() != null && !item.amapPoiId().isBlank()
                && candidate.amapPoiId() != null
                && item.amapPoiId().trim().equals(candidate.amapPoiId().trim());
    }

    private static String candidateKey(RepairCandidate candidate) {
        if (candidate.amapPoiId() != null && !candidate.amapPoiId().isBlank()) {
            return candidate.amapPoiId();
        }
        return candidate.poiName() == null ? "?" : candidate.poiName();
    }

    private static String itemKey(PlanItem item) {
        if (item.amapPoiId() != null && !item.amapPoiId().isBlank()) {
            return item.amapPoiId();
        }
        return item.poiName() == null ? "?" : item.poiName();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    /** 解析 HH:mm（允许跨 24:00 的分钟文本）；非法返回 null。 */
    private static Integer parseMinutes(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String[] parts = value.trim().split(":");
        if (parts.length < 2) {
            return null;
        }
        try {
            int hours = Integer.parseInt(parts[0]);
            int minutes = Integer.parseInt(parts[1]);
            if (hours < 0 || minutes < 0 || minutes > 59) {
                return null;
            }
            return hours * 60 + minutes;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
