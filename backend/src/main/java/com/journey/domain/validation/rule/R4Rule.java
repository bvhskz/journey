package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.analysis.BudgetEstimator;
import com.journey.domain.validation.analysis.PreferenceScorer;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.DaySchedule;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ItemSchedule;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.util.GeoUtil;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R4.1 偏好覆盖（trip 级）与 R4.2 预算区间（按天判定）。
 *
 * <p>R4.1：偏好为空 N/A；覆盖率 &lt; 阈值（初始 0.50）warn；标签规范化后精确比对。
 *
 * <p>R4.2：单日人均 = Σ(price_min + price_max)/2；空日 N/A；价格缺失 unknown，
 * 不按 0 元计算；落在预算区间之外 warn。
 */
public final class R4Rule {

    static final int PENALTY_R4_1_WARN = 3;
    static final int PENALTY_R4_2_WARN = 4;

    private final EngineConfig config;

    public R4Rule(EngineConfig config) {
        this.config = config;
    }

    public List<Finding> validate(TripInput trip, ScheduleResult schedule, RuleDataProvider data) {
        List<Finding> findings = new ArrayList<>();
        // 阶段五 5.3：两个开关都关 → 不产出任何 finding（与 R1Rule 同一套写法）
        if (!config.ruleR41Enabled() && !config.ruleR42Enabled()) {
            return findings;
        }
        if (config.ruleR41Enabled()) {
            List<PlanItem> allItems = new ArrayList<>();
            for (DaySchedule day : schedule.days()) {
                for (ItemSchedule item : day.items()) {
                    allItems.add(item.item());
                }
            }
            findings.add(preferenceCoverage(trip, allItems, data));
        }
        if (config.ruleR42Enabled()) {
            for (DaySchedule day : schedule.days()) {
                findings.add(dayBudget(trip, day, data));
            }
        }
        return findings;
    }

    /**
     * R4.1 偏好覆盖（trip 级）：只依赖全行程项目的标签集合，供增量重校验单独调用。
     */
    public Finding preferenceCoverage(TripInput trip, Collection<PlanItem> allItems,
                                      RuleDataProvider data) {
        Set<String> itemTags = new LinkedHashSet<>();
        if (allItems != null) {
            for (PlanItem item : allItems) {
                itemTags.addAll(data.tagsOf(item));
            }
        }
        PreferenceScorer.CoverageResult coverage = PreferenceScorer.score(trip.tags(), itemTags);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("preferenceCount", coverage.preferenceCount());

        if (coverage.preferenceCount() == 0) {
            evidence.put("reason", "NO_PREFERENCES");
            return tripFinding(RuleCode.R4_1, FindingLevel.NA, evidence, null, 0);
        }

        evidence.put("hitTags", coverage.hitTags());
        evidence.put("missedTags", coverage.missedTags());
        evidence.put("coverage", GeoUtil.round(coverage.coverage(), 4));
        evidence.put("threshold", config.coverageThreshold());

        boolean warn = coverage.coverage() < config.coverageThreshold();
        String suggestion = warn
                ? "偏好覆盖 " + Math.round(coverage.coverage() * 100) + "%（命中 "
                        + coverage.hitTags().size() + "/" + coverage.preferenceCount()
                        + "，阈值 " + config.coverageThreshold() + "）：未覆盖「"
                        + String.join("、", coverage.missedTags())
                        + "」，请补充对应标签的 POI 或调整偏好"
                : null;
        return tripFinding(RuleCode.R4_1, warn ? FindingLevel.WARN : FindingLevel.PASS, evidence,
                suggestion, warn ? PENALTY_R4_1_WARN : 0);
    }

    /**
     * R4.2 预算区间（按天）：供增量重校验只对受影响天调用。
     */
    public Finding dayBudget(TripInput trip, DaySchedule day, RuleDataProvider data) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("itemCount", day.items().size());

        if (day.empty()) {
            evidence.put("reason", "EMPTY_DAY");
            return dayFinding(day, FindingLevel.NA, evidence, null, 0);
        }

        List<PlanItem> items = day.items().stream().map(ItemSchedule::item).toList();
        BudgetEstimator.Estimate estimate = BudgetEstimator.estimate(items, data::priceOf);
        if (!estimate.complete()) {
            evidence.put("reason", "PRICE_MISSING");
            evidence.put("missingPoiNames", estimate.missingPoiNames());
            return dayFinding(day, FindingLevel.UNKNOWN, evidence, null, 0);
        }
        if (trip.budgetMin() == null || trip.budgetMax() == null) {
            evidence.put("reason", "MISSING_BUDGET");
            return dayFinding(day, FindingLevel.UNKNOWN, evidence, null, 0);
        }

        BigDecimal perCapita = estimate.perCapita();
        evidence.put("perCapita", perCapita);
        evidence.put("budgetMin", trip.budgetMin());
        evidence.put("budgetMax", trip.budgetMax());

        boolean warn = perCapita.compareTo(BigDecimal.valueOf(trip.budgetMin())) < 0
                || perCapita.compareTo(BigDecimal.valueOf(trip.budgetMax())) > 0;
        String suggestion = warn
                ? "第 " + day.day().dayNo() + " 天人均估算 "
                        + perCapita.stripTrailingZeros().toPlainString()
                        + " 元，超出预算区间 " + trip.budgetMin() + "–" + trip.budgetMax()
                        + " 元：请调整当日项目组合"
                : null;
        return dayFinding(day, warn ? FindingLevel.WARN : FindingLevel.PASS, evidence,
                suggestion, warn ? PENALTY_R4_2_WARN : 0);
    }

    private Finding tripFinding(RuleCode ruleCode, FindingLevel level, Map<String, Object> evidence,
                                String suggestion, int penalty) {
        return new Finding(null, ruleCode, config.ruleVersion(), level, evidence, suggestion,
                penalty, false, null);
    }

    private Finding dayFinding(DaySchedule day, FindingLevel level, Map<String, Object> evidence,
                               String suggestion, int penalty) {
        return new Finding(
                new ItemRef(day.day().dayNo(), 0),
                RuleCode.R4_2,
                config.ruleVersion(),
                level,
                evidence,
                suggestion,
                penalty,
                false,
                null);
    }
}
