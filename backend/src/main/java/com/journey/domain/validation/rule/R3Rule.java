package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.analysis.DetourIndexAnalyzer;
import com.journey.domain.validation.analysis.GeoPoint;
import com.journey.domain.validation.engine.DaySchedule;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ItemSchedule;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.util.GeoUtil;
import com.journey.domain.validation.util.NameUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R3.1 绕行指数与 R3.2 折返检测（按天判定）。
 *
 * <p>R3.1：actual = 相邻点直线距离之和；best = 固定首点 2-opt 开放路径长度；
 * 指数恒 ≥ 1，超过阈值 warn。点数 ≤2 记 N/A，任一点缺坐标 unknown。
 *
 * <p>R3.2：同一天出现 A→B→A 型重复访问时 warn；按 POI ID 识别，缺失时按规范化名称。
 * 点数 ≤2 记 N/A。
 */
public final class R3Rule {

    static final int PENALTY_R3_1_WARN = 5;
    static final int PENALTY_R3_2_WARN = 3;

    private final EngineConfig config;
    private final DetourIndexAnalyzer detourAnalyzer = new DetourIndexAnalyzer();

    public R3Rule(EngineConfig config) {
        this.config = config;
    }

    public List<Finding> validate(ScheduleResult schedule) {
        List<Finding> findings = new ArrayList<>();
        // 阶段五 5.3：两个开关都关 → 不产出任何 finding（与 R1Rule 同一套写法）
        if (!config.ruleR31Enabled() && !config.ruleR32Enabled()) {
            return findings;
        }
        for (DaySchedule day : schedule.days()) {
            if (config.ruleR31Enabled()) {
                findings.add(r31(day));
            }
            if (config.ruleR32Enabled()) {
                findings.add(r32(day));
            }
        }
        return findings;
    }

    private Finding r31(DaySchedule day) {
        List<ItemSchedule> items = day.items();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("itemCount", items.size());

        if (items.size() <= 2) {
            evidence.put("reason", "LESS_THAN_3_POINTS");
            return dayFinding(day, RuleCode.R3_1, FindingLevel.NA, evidence, null, 0);
        }

        List<String> missing = new ArrayList<>();
        List<GeoPoint> points = new ArrayList<>(items.size());
        for (ItemSchedule item : items) {
            PlanItem planItem = item.item();
            if (planItem.lng() == null || planItem.lat() == null) {
                missing.add(planItem.poiName());
            } else {
                points.add(new GeoPoint(planItem.lng(), planItem.lat()));
            }
        }
        if (!missing.isEmpty()) {
            evidence.put("reason", "MISSING_COORDINATES");
            evidence.put("missingPoiNames", missing);
            return dayFinding(day, RuleCode.R3_1, FindingLevel.UNKNOWN, evidence, null, 0);
        }

        DetourIndexAnalyzer.DetourResult result = detourAnalyzer.analyze(points);
        double actual = GeoUtil.round(result.actual(), 2);
        double best = GeoUtil.round(result.best(), 2);
        double index = GeoUtil.round(result.index(), 4);
        evidence.put("actual", actual);
        evidence.put("best", best);
        evidence.put("index", index);
        evidence.put("threshold", config.detourThreshold());

        boolean warn = result.index() > config.detourThreshold();
        FindingLevel level = warn ? FindingLevel.WARN : FindingLevel.PASS;
        return dayFinding(day, RuleCode.R3_1, level, evidence,
                warn ? "第 " + day.day().dayNo() + " 天绕行指数 " + index + " 超过阈值 "
                        + config.detourThreshold() + "（实际 " + actual + " / 最优 " + best
                        + "）：请调整当天顺序以减少折返" : null,
                warn ? PENALTY_R3_1_WARN : 0);
    }

    private Finding r32(DaySchedule day) {
        List<ItemSchedule> items = day.items();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("itemCount", items.size());

        if (items.size() <= 2) {
            evidence.put("reason", "LESS_THAN_3_POINTS");
            return dayFinding(day, RuleCode.R3_2, FindingLevel.NA, evidence, null, 0);
        }

        List<Map<String, Object>> triplets = new ArrayList<>();
        for (int i = 0; i + 2 < items.size(); i++) {
            PlanItem first = items.get(i).item();
            PlanItem second = items.get(i + 1).item();
            PlanItem third = items.get(i + 2).item();
            String firstKey = keyOf(first, i);
            String secondKey = keyOf(second, i + 1);
            String thirdKey = keyOf(third, i + 2);
            if (firstKey.equals(thirdKey) && !firstKey.equals(secondKey)) {
                Map<String, Object> triplet = new LinkedHashMap<>();
                triplet.put("positions", List.of(i + 1, i + 2, i + 3));
                triplet.put("poiName", first.poiName());
                if (first.amapPoiId() != null && !first.amapPoiId().isBlank()) {
                    triplet.put("amapPoiId", first.amapPoiId());
                }
                triplets.add(triplet);
            }
        }

        boolean warn = !triplets.isEmpty();
        evidence.put("triplets", triplets);
        FindingLevel level = warn ? FindingLevel.WARN : FindingLevel.PASS;
        return dayFinding(day, RuleCode.R3_2, level, evidence,
                warn ? backtrackSuggestion(day, triplets) : null,
                warn ? PENALTY_R3_2_WARN : 0);
    }

    private static String backtrackSuggestion(DaySchedule day, List<Map<String, Object>> triplets) {
        Map<String, Object> first = triplets.get(0);
        Object poiName = first.get("poiName");
        Object positions = first.get("positions");
        String positionText = String.valueOf(positions).replaceAll("[\\[\\]\\s]", "").replace(",", "、");
        String suffix = triplets.size() > 1 ? "等 " + triplets.size() + " 处" : "";
        return "第 " + day.day().dayNo() + " 天存在 A→B→A 折返（"
                + (poiName == null ? "同一地点" : "「" + poiName + "」")
                + "，位置 " + positionText + " 项" + suffix
                + "）：请调整顺序避免重复往返";
    }

    private static String keyOf(PlanItem item, int position) {
        if (item.amapPoiId() != null && !item.amapPoiId().isBlank()) {
            return "id:" + item.amapPoiId();
        }
        String name = NameUtil.normalize(item.poiName());
        return name.isEmpty() ? "item:" + position : "name:" + name;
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
}
