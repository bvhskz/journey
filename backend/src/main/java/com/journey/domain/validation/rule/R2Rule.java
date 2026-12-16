package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.DaySchedule;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ItemSchedule;
import com.journey.domain.validation.engine.ScheduleEngine;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.util.TimeUtil;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R2.1–R2.4 时空可行性规则。
 *
 * <p><b>R2.1 通勤时耗</b>：仅当 {@code declaredCommuteMin} 有值时比较声明值与调度实算值，
 * |Δ| &gt; 阈值（初始 10 分钟）warn；无声明 N/A；路径失败 unknown。
 *
 * <p><b>R2.2 到达时刻</b>：仅当 {@code requestedStartTime} 有值时判定，
 * requested &lt; earliest 判 fail；无请求 N/A；路径失败 unknown。
 *
 * <p><b>R2.3 开放时间窗</b>：整段游览必须落在同一开放段内且开始不晚于 lastEntry；
 * 闭馆日 fail；缺开放数据或路径失败 unknown。
 *
 * <p><b>R2.4 单日总时长</b>：daySpan = 最后一项 computedEnd − dayStartTime，超过节奏预算 fail；
 * 空日 N/A；缺 origin 或任一段路径失败 unknown。
 *
 * <p>R2.1/R2.2 仅在 {@link RuleDataProvider#supportsNetworkRules()} 为 true 时产出，
 * 阶段二本地夹具保持零变化；R2.3/R2.4 不依赖联网能力。
 */
public final class R2Rule {

    static final int PENALTY_R2_1_WARN = 4;
    static final int PENALTY_R2_2_FAIL = 12;
    static final int PENALTY_R2_3_FAIL = 12;
    static final int PENALTY_R2_4_FAIL = 10;
    static final int ATTEMPTS = 3;

    private final EngineConfig config;

    public R2Rule(EngineConfig config) {
        this.config = config == null ? EngineConfig.defaults() : config;
    }

    public List<Finding> validate(TripInput trip, ScheduleResult schedule, RuleDataProvider data) {
        List<Finding> findings = new ArrayList<>();
        for (DaySchedule day : schedule.days()) {
            if (day.originMissing()) {
                findings.add(missingOrigin(day));
            }
            List<ItemSchedule> items = day.items();
            for (int i = 0; i < items.size(); i++) {
                ItemSchedule item = items.get(i);
                if (data.supportsNetworkRules()) {
                    Finding r21 = r21(trip, day, items, i);
                    if (r21 != null) {
                        findings.add(r21);
                    }
                    Finding r22 = r22(day, items, i);
                    if (r22 != null) {
                        findings.add(r22);
                    }
                }
                if (config.ruleR23Enabled()) {
                    findings.add(r23(day, item, data));
                }
            }
            if (config.ruleR24Enabled()) {
                findings.add(r24(trip, day));
            }
        }
        return findings;
    }

    // ------------------------------------------------------------ R2.1 通勤时耗

    private Finding r21(TripInput trip, DaySchedule day, List<ItemSchedule> items, int index) {
        if (!config.ruleR21Enabled()) {
            return null;
        }
        ItemSchedule item = items.get(index);
        PlanItem planItem = item.item();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("actualMode", actualMode(trip, planItem));

        Integer declared = planItem.declaredCommuteMin();
        if (declared == null) {
            evidence.put("declaredCommuteMin", null);
            evidence.put("reason", "NO_DECLARATION");
            return itemFinding(day, item, RuleCode.R2_1, FindingLevel.NA, evidence, null, 0);
        }
        evidence.put("declaredCommuteMin", declared);

        if (item.pathFailed() || item.commuteMin() == null) {
            addUnknown(evidence, day.pathFailureReason());
            return itemFinding(day, item, RuleCode.R2_1, FindingLevel.UNKNOWN, evidence,
                    quote(legName(trip, items, index)) + "路径暂不可用（"
                            + failureLabel(day.pathFailureReason())
                            + "）：通勤偏差暂无法判定，请稍后重试", 0);
        }

        int actual = item.commuteMin();
        int delta = Math.abs(declared - actual);
        evidence.put("actualCommuteMin", actual);
        evidence.put("actualLeg", legName(trip, items, index));
        evidence.put("deltaMin", delta);
        evidence.put("thresholdMin", config.commuteDeviationThreshold());

        boolean warn = delta > config.commuteDeviationThreshold();
        return itemFinding(day, item, RuleCode.R2_1,
                warn ? FindingLevel.WARN : FindingLevel.PASS,
                evidence,
                warn ? quote(legName(trip, items, index)) + "声明通勤 " + declared
                        + " 分钟、实算 " + actual + " 分钟，偏差 " + delta
                        + " 分钟超过阈值 " + config.commuteDeviationThreshold()
                        + " 分钟：请核实声明值或调整交通方式" : null,
                warn ? PENALTY_R2_1_WARN : 0);
    }

    // ------------------------------------------------------------ R2.2 到达时刻

    private Finding r22(DaySchedule day, List<ItemSchedule> items, int index) {
        if (!config.ruleR22Enabled()) {
            return null;
        }
        ItemSchedule item = items.get(index);
        PlanItem planItem = item.item();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("dayStart", dayStartText(day));

        LocalTime requested = planItem.requestedStartTime();
        if (requested == null) {
            evidence.put("requestedStartTime", null);
            evidence.put("reason", "NO_REQUEST");
            evidence.put("earliestStartTime", item.earliestStartText());
            return itemFinding(day, item, RuleCode.R2_2, FindingLevel.NA, evidence, null, 0);
        }
        evidence.put("requestedStartTime", TimeUtil.formatHm(requested));

        if (item.pathFailed() || item.earliestStartMin() == null) {
            evidence.put("earliestStartTime", null);
            addUnknown(evidence, day.pathFailureReason());
            return itemFinding(day, item, RuleCode.R2_2, FindingLevel.UNKNOWN, evidence,
                    quote(planItem.poiName()) + "路径暂不可用（"
                            + failureLabel(day.pathFailureReason())
                            + "）：请求时刻暂无法判定，请稍后重试", 0);
        }

        evidence.put("earliestStartTime", item.earliestStartText());
        boolean fail = TimeUtil.minutesOf(requested) < item.earliestStartMin();
        return itemFinding(day, item, RuleCode.R2_2,
                fail ? FindingLevel.FAIL : FindingLevel.PASS,
                evidence,
                fail ? quote(planItem.poiName()) + "请求时刻 "
                        + TimeUtil.formatHm(requested) + " 早于最早可行时刻 "
                        + item.earliestStartText() + "：请推迟请求时刻或调整前一天行程" : null,
                fail ? PENALTY_R2_2_FAIL : 0);
    }

    // ------------------------------------------------------------ R2.3 开放时间窗

    private Finding r23(DaySchedule day, ItemSchedule item, RuleDataProvider data) {
        PlanItem planItem = item.item();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("poiName", planItem.poiName());

        if (item.pathFailed()) {
            evidence.put("reason", "PATH_FAILED");
            addUnknown(evidence, day.pathFailureReason());
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.UNKNOWN,
                    evidence, quote(planItem.poiName()) + "路径暂不可用（"
                            + failureLabel(day.pathFailureReason())
                            + "）：开放时间窗暂无法判定，请稍后重试", 0, item.category().durationSource());
        }

        OpenPeriodInfo open = data.openPeriodOf(planItem, day.day().date());
        if (open == null || (!open.closed() && open.segments().isEmpty())) {
            evidence.put("reason", "NO_OPEN_PERIOD");
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.UNKNOWN,
                    evidence, missingOpenDataSuggestion(planItem, day), 0, item.category().durationSource());
        }

        evidence.put("closed", open.closed());
        putIfPresent(evidence, "source", open.source());
        evidence.put("start", item.plannedStartText());
        evidence.put("end", item.endText());
        evidence.put("openSegments", segmentsEvidence(open.segments()));

        if (open.closed()) {
            String when = day.day().date() == null
                    ? "当天" : " " + day.day().date() + " ";
            String suggestion = day.day().date() == null
                    ? quote(planItem.poiName()) + "当天闭馆：请调整到相邻日或替换为其他 POI"
                    : quote(planItem.poiName()) + "在" + when + "闭馆：请调整到相邻日或替换为其他 POI";
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.FAIL, evidence,
                    suggestion, PENALTY_R2_3_FAIL,
                    item.category().durationSource());
        }

        boolean hasUsableSegment = false;
        boolean pass = false;
        for (OpenSegment segment : open.segments()) {
            if (segment.openTime() == null || segment.closeTime() == null) {
                continue;
            }
            hasUsableSegment = true;
            int openMin = TimeUtil.minutesOf(segment.openTime());
            int closeMin = TimeUtil.minutesOf(segment.closeTime());
            int lastEntryMin = TimeUtil.minutesOf(segment.effectiveLastEntry());
            if (item.plannedStartMin() >= openMin
                    && item.endMin() <= closeMin
                    && item.plannedStartMin() <= lastEntryMin) {
                pass = true;
                break;
            }
        }

        if (!hasUsableSegment) {
            evidence.put("reason", "NO_OPEN_PERIOD");
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.UNKNOWN,
                    evidence, missingOpenDataSuggestion(planItem, day), 0,
                    item.category().durationSource());
        }

        FindingLevel level = pass ? FindingLevel.PASS : FindingLevel.FAIL;
        String suggestion = pass ? null
                : quote(planItem.poiName()) + "计划 " + item.plannedStartText() + "–"
                        + item.endText()
                        + " 未完整落在开放时段内（或晚于最晚入场时刻）：请移至开放时段内或调整到相邻日";
        int penalty = pass ? 0 : PENALTY_R2_3_FAIL;
        return finding(day, planItem, RuleCode.R2_3, level, evidence, suggestion, penalty,
                item.category().durationSource());
    }

    // ------------------------------------------------------------ R2.4 单日总时长

    private Finding r24(TripInput trip, DaySchedule day) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        if (day.empty()) {
            evidence.put("reason", "EMPTY_DAY");
            return dayFinding(day, RuleCode.R2_4, FindingLevel.NA, evidence, null, 0);
        }
        if (day.originMissing()) {
            evidence.put("reason", "MISSING_ORIGIN");
            return dayFinding(day, RuleCode.R2_4, FindingLevel.UNKNOWN, evidence,
                    "未填写出发地：请补充出发地名称与坐标后重新校验", 0);
        }
        if (day.pathFailed() || day.daySpanMin() == null) {
            evidence.put("reason", "PATH_FAILED");
            addUnknown(evidence, day.pathFailureReason());
            return dayFinding(day, RuleCode.R2_4, FindingLevel.UNKNOWN, evidence,
                    "路径暂不可用（" + failureLabel(day.pathFailureReason())
                            + "）：单日跨度暂无法判定，请稍后重试", 0);
        }

        int daySpan = day.daySpanMin();
        int budget = config.paceBudgetMinutes(trip.pace());
        evidence.put("daySpan", daySpan);
        evidence.put("paceBudget", budget);
        evidence.put("commuteTotal", day.commuteTotal());
        evidence.put("durationTotal", day.durationTotal());
        evidence.put("bufferTotal", day.bufferTotal());
        evidence.put("idleMin", day.idleMin());
        evidence.put("dayStart", dayStartText(day));
        evidence.put("lastEnd", lastEndText(day));

        boolean fail = daySpan > budget;
        FindingLevel level = fail ? FindingLevel.FAIL : FindingLevel.PASS;
        String suggestion = fail ? "第 " + day.day().dayNo() + " 天预计跨度 " + daySpan
                + " 分钟，超过「" + paceLabel(trip.pace()) + "」预算 " + budget
                + " 分钟：请移出部分项目或调整到相邻日" : null;
        return dayFinding(day, RuleCode.R2_4, level, evidence, suggestion,
                fail ? PENALTY_R2_4_FAIL : 0);
    }

    private Finding missingOrigin(DaySchedule day) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("reason", "MISSING_ORIGIN");
        return dayFinding(day, RuleCode.MISSING_ORIGIN, FindingLevel.WARN, evidence,
                "未填写出发地：请补充出发地名称与坐标，否则通勤与单日跨度无法判定", 0);
    }

    // ------------------------------------------------------------ 工具

    private Finding itemFinding(DaySchedule day, ItemSchedule item, RuleCode ruleCode,
                                FindingLevel level, Map<String, Object> evidence,
                                String suggestion, int penalty) {
        return finding(day, item.item(), ruleCode, level, evidence, suggestion, penalty,
                item.category().durationSource());
    }

    private Finding finding(DaySchedule day, PlanItem item, RuleCode ruleCode,
                            FindingLevel level, Map<String, Object> evidence,
                            String suggestion, int penalty, String durationSource) {
        return new Finding(
                new ItemRef(day.day().dayNo(), item.orderNo()),
                ruleCode,
                config.ruleVersion(),
                level,
                evidence,
                suggestion,
                penalty,
                false,
                durationSource);
    }

    private Finding dayFinding(DaySchedule day, RuleCode ruleCode, FindingLevel level,
                               Map<String, Object> evidence, String suggestion, int penalty) {
        return new Finding(
                new ItemRef(day.day().dayNo(), 0),
                ruleCode,
                config.ruleVersion(),
                level,
                evidence,
                suggestion,
                penalty,
                false,
                null);
    }

    private static void addUnknown(Map<String, Object> evidence, UnknownReason reason) {
        if (reason != null) {
            evidence.put("unknownReason", reason.name());
            evidence.put("attempts", ATTEMPTS);
        } else {
            evidence.put("reason", "PATH_FAILED");
        }
    }

    private static String actualMode(TripInput trip, PlanItem item) {
        String mode = item.transportMode();
        if (mode == null || mode.isBlank()) {
            mode = trip.transportMode();
        }
        return mode == null || mode.isBlank() ? "TRANSIT" : mode;
    }

    private static String legName(TripInput trip, List<ItemSchedule> items, int index) {
        String from;
        if (index > 0) {
            from = items.get(index - 1).item().poiName();
        } else {
            from = trip.origin() == null ? null : trip.origin().name();
        }
        String to = items.get(index).item().poiName();
        return (from == null || from.isBlank() ? "出发地" : from) + "→"
                + (to == null ? "" : to);
    }

    private static List<Map<String, Object>> segmentsEvidence(List<OpenSegment> segments) {
        List<Map<String, Object>> result = new ArrayList<>(segments.size());
        for (OpenSegment segment : segments) {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("openTime", TimeUtil.formatHm(segment.openTime()));
            node.put("closeTime", TimeUtil.formatHm(segment.closeTime()));
            node.put("lastEntryTime", TimeUtil.formatHm(segment.lastEntryTime()));
            result.add(node);
        }
        return result;
    }

    private String dayStartText(DaySchedule day) {
        if (day.day().dayStartTime() != null) {
            return TimeUtil.formatHm(day.day().dayStartTime());
        }
        String configured = config.defaultDayStart();
        if (configured != null && !configured.isBlank()) {
            try {
                return TimeUtil.formatHm(java.time.LocalTime.parse(configured.trim()));
            } catch (java.time.format.DateTimeParseException ignored) {
                // fall through
            }
        }
        return TimeUtil.formatHm(ScheduleEngine.DEFAULT_DAY_START_MIN);
    }

    private static String lastEndText(DaySchedule day) {
        if (day.items().isEmpty()) {
            return null;
        }
        return day.items().get(day.items().size() - 1).endText();
    }

    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }

    private static String quote(String name) {
        return name == null || name.isBlank() ? "该 POI" : "「" + name.trim() + "」";
    }

    private static String failureLabel(UnknownReason reason) {
        if (reason == null) {
            return "原因未知";
        }
        return switch (reason) {
            case AMAP_TIMEOUT -> "高德接口超时";
            case AMAP_QUOTA -> "高德配额用尽";
            case RATE_LIMITED -> "触发限流";
        };
    }

    private static String paceLabel(String pace) {
        if (pace == null) {
            return "标准";
        }
        return switch (pace.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "EASY" -> "轻松";
            case "COMPACT" -> "紧凑";
            default -> "标准";
        };
    }

    private static String missingOpenDataSuggestion(PlanItem item, DaySchedule day) {
        if (day.day().date() == null) {
            return "缺少" + quote(item.poiName()) + "当天的开放时段数据：请补充知识库或人工确认后重新校验";
        }
        return "缺少" + quote(item.poiName()) + "在 " + day.day().date()
                + " 的开放时段数据：请补充知识库或人工确认后重新校验";
    }
}
