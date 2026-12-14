package com.journey.domain.validation.repair;

import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import com.journey.domain.validation.rule.R4Rule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 增量重校验器：只对动作受影响的日期重新调度与判定，其余日期的 findings 原样保留。
 *
 * <p>受影响天重跑 {@code ScheduleEngine} 与 {@code R1/R2/R3/R4(R4.2)} 规则；
 * trip 级 {@code R4.1} 依赖全行程标签集合，仅用本地标签数据重算，不触发外部调用。
 * 未受影响天不会调用 {@code poiLookupOf} / {@code commuteOutcome}。
 */
public final class IncrementalRevalidator {

    private static final Logger log = LoggerFactory.getLogger(IncrementalRevalidator.class);

    private final EngineConfig config;
    private final RuleDataProvider data;

    public IncrementalRevalidator(EngineConfig config, RuleDataProvider data) {
        this.config = config == null ? EngineConfig.defaults() : config;
        this.data = Objects.requireNonNull(data, "data");
    }

    /**
     * 对 {@code affectedDayNos} 覆盖的日期做增量重校验并合并 findings。
     *
     * @param fullTrip        当前完整行程
     * @param previousFindings 当前已持有的 findings（未受影响天直接沿用）
     * @param affectedDayNos  动作影响的日期集合（不存在于行程中的值会被忽略）
     */
    public RevalidationOutcome revalidate(TripInput fullTrip,
                                          List<Finding> previousFindings,
                                          Set<Integer> affectedDayNos) {
        Objects.requireNonNull(fullTrip, "fullTrip");
        List<Finding> previous = previousFindings == null ? List.of() : previousFindings;

        Set<Integer> allDayNos = new LinkedHashSet<>();
        for (DayPlan day : fullTrip.days()) {
            if (day != null && day.dayNo() != null) {
                allDayNos.add(day.dayNo());
            }
        }
        Set<Integer> affected = new LinkedHashSet<>();
        if (affectedDayNos != null) {
            for (Integer dayNo : affectedDayNos) {
                if (dayNo != null && allDayNos.contains(dayNo)) {
                    affected.add(dayNo);
                }
            }
        }
        Set<Integer> reused = new LinkedHashSet<>(allDayNos);
        reused.removeAll(affected);

        List<DayPlan> subDays = new ArrayList<>();
        for (DayPlan day : fullTrip.days()) {
            if (day != null && day.dayNo() != null && affected.contains(day.dayNo())) {
                subDays.add(day);
            }
        }

        List<Finding> fresh = new ArrayList<>();
        List<PlanItem> allItems = new ArrayList<>();
        for (DayPlan day : fullTrip.days()) {
            if (day != null && day.items() != null) {
                allItems.addAll(day.items());
            }
        }
        if (!subDays.isEmpty()) {
            TripInput subTrip = new TripInput(
                    fullTrip.tripId(),
                    fullTrip.destinationCity(),
                    fullTrip.pace(),
                    fullTrip.budgetMin(),
                    fullTrip.budgetMax(),
                    fullTrip.tags(),
                    fullTrip.origin(),
                    fullTrip.transportMode(),
                    subDays);
            ValidationEngine engine = new ValidationEngine(config);
            ScheduleResult schedule = engine.schedule(subTrip, data);
            List<Finding> evaluated = engine.evaluate(subTrip, schedule, data);
            for (Finding finding : evaluated) {
                // subTrip 只含受影响天，R4.1 必须用全行程重算，这里丢弃子集结果
                if (finding.ruleCode() == RuleCode.R4_1) {
                    continue;
                }
                fresh.add(finding);
            }
        }
        R4Rule r4Rule = new R4Rule(config);
        fresh.add(r4Rule.preferenceCoverage(fullTrip, allItems, data));

        List<Finding> merged = new ArrayList<>();
        for (Finding finding : previous) {
            if (finding == null) {
                continue;
            }
            if (finding.ruleCode() == RuleCode.R4_1) {
                continue;
            }
            ItemRef ref = finding.itemRef();
            if (ref != null && ref.dayNo() != null && affected.contains(ref.dayNo())) {
                continue;
            }
            merged.add(finding);
        }
        merged.addAll(fresh);

        log.info("Incremental revalidation: affectedDays={}, reusedDays={}, revalidatedItems={}, findings={}",
                affected, reused, itemRefs(subDays), merged.size());
        return new RevalidationOutcome(
                List.copyOf(merged), Set.copyOf(affected), Set.copyOf(reused));
    }

    private static List<String> itemRefs(List<DayPlan> days) {
        List<String> refs = new ArrayList<>();
        for (DayPlan day : days) {
            if (day.items() == null) {
                continue;
            }
            for (PlanItem item : day.items()) {
                refs.add(day.dayNo() + ":" + item.orderNo());
            }
        }
        return refs;
    }

    public record RevalidationOutcome(
            List<Finding> findings,
            Set<Integer> affectedDays,
            Set<Integer> reusedDays
    ) {
        public RevalidationOutcome {
            findings = findings == null ? List.of() : List.copyOf(findings);
            affectedDays = affectedDays == null ? Set.of() : Set.copyOf(affectedDays);
            reusedDays = reusedDays == null ? Set.of() : Set.copyOf(reusedDays);
        }
    }
}
