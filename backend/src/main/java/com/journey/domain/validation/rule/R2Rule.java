package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R2.3 开放时间窗与 R2.4 单日总时长（阶段二本地规则）。
 *
 * <p>R2.3 按项判定：整段游览必须落在<b>同一</b>开放段内且开始不晚于 lastEntry；
 * 闭馆日 fail；缺开放数据或路径失败 unknown。
 *
 * <p>R2.4 按天判定：daySpan = 最后一项 computedEnd − dayStartTime，超过节奏预算 fail；
 * 空日 N/A；缺 origin 或任一段路径失败 unknown。组件和与 idleMin 只进证据。
 */
public final class R2Rule {

    static final int PENALTY_R2_3_FAIL = 12;
    static final int PENALTY_R2_4_FAIL = 10;

    private final EngineConfig config;

    public R2Rule(EngineConfig config) {
        this.config = config;
    }

    public List<Finding> validate(TripInput trip, ScheduleResult schedule, RuleDataProvider data) {
        List<Finding> findings = new ArrayList<>();
        for (DaySchedule day : schedule.days()) {
            if (day.originMissing()) {
                findings.add(missingOrigin(day));
            }
            for (ItemSchedule item : day.items()) {
                findings.add(r23(day, item, data));
            }
            findings.add(r24(trip, day));
        }
        return findings;
    }

    private Finding r23(DaySchedule day, ItemSchedule item, RuleDataProvider data) {
        PlanItem planItem = item.item();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("poiName", planItem.poiName());

        if (item.pathFailed()) {
            evidence.put("reason", "PATH_FAILED");
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.UNKNOWN,
                    evidence, null, 0, item.category().durationSource());
        }

        OpenPeriodInfo open = data.openPeriodOf(planItem, day.day().date());
        if (open == null || (!open.closed() && open.segments().isEmpty())) {
            evidence.put("reason", "NO_OPEN_PERIOD");
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.UNKNOWN,
                    evidence, null, 0, item.category().durationSource());
        }

        evidence.put("closed", open.closed());
        putIfPresent(evidence, "source", open.source());
        evidence.put("start", item.plannedStartText());
        evidence.put("end", item.endText());
        evidence.put("openSegments", segmentsEvidence(open.segments()));

        if (open.closed()) {
            return finding(day, planItem, RuleCode.R2_3, FindingLevel.FAIL, evidence,
                    "闭馆日：调整到相邻日或替换 POI", PENALTY_R2_3_FAIL,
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
                    evidence, null, 0, item.category().durationSource());
        }

        FindingLevel level = pass ? FindingLevel.PASS : FindingLevel.FAIL;
        String suggestion = pass ? null : "开放时间窗不满足：移至开放时段内或调整到相邻日";
        int penalty = pass ? 0 : PENALTY_R2_3_FAIL;
        return finding(day, planItem, RuleCode.R2_3, level, evidence, suggestion, penalty,
                item.category().durationSource());
    }

    private Finding r24(TripInput trip, DaySchedule day) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        if (day.empty()) {
            evidence.put("reason", "EMPTY_DAY");
            return dayFinding(day, RuleCode.R2_4, FindingLevel.NA, evidence, null, 0);
        }
        if (day.originMissing()) {
            evidence.put("reason", "MISSING_ORIGIN");
            return dayFinding(day, RuleCode.R2_4, FindingLevel.UNKNOWN, evidence, null, 0);
        }
        if (day.pathFailed() || day.daySpanMin() == null) {
            evidence.put("reason", "PATH_FAILED");
            return dayFinding(day, RuleCode.R2_4, FindingLevel.UNKNOWN, evidence, null, 0);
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
        String suggestion = fail ? "单日跨度过长：移出部分项目或换到相邻日" : null;
        return dayFinding(day, RuleCode.R2_4, level, evidence, suggestion,
                fail ? PENALTY_R2_4_FAIL : 0);
    }

    private Finding missingOrigin(DaySchedule day) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("reason", "MISSING_ORIGIN");
        return dayFinding(day, RuleCode.MISSING_ORIGIN, FindingLevel.WARN, evidence,
                "补充出发地以获得通勤与单日跨度判定", 0);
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

    private static String dayStartText(DaySchedule day) {
        return day.day().dayStartTime() == null
                ? TimeUtil.formatHm(ScheduleEngine.DEFAULT_DAY_START_MIN)
                : TimeUtil.formatHm(day.day().dayStartTime());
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
}
