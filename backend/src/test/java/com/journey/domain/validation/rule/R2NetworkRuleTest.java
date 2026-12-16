package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.CommuteOutcome;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ScheduleEngine;
import com.journey.domain.validation.engine.ScheduleResult;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 阶段三 3.5：R2.1 通勤偏差 / R2.2 到达时刻分支、N/A、unknown 原因码与开关。
 *
 * <p>调度链与 B 的标注样本一致：09:00 出发，origin→item1 32 分 + buffer 10 + 游览 60，
 * item1→item2 19 分 + buffer 10 → item2 earliest=11:11。
 */
class R2NetworkRuleTest {

    private static final double ORIGIN_LNG = 113.269;
    private static final double ORIGIN_LAT = 22.988;

    @Test
    void r21PassesWhenDeltaWithin10Minutes() {
        Finding r21 = r21(30, 32, false);
        assertThat(r21.level()).isEqualTo(FindingLevel.PASS);
        assertThat(r21.penalty()).isZero();
        assertThat(r21.evidence().get("declaredCommuteMin")).isEqualTo(30);
        assertThat(r21.evidence().get("actualCommuteMin")).isEqualTo(32);
        assertThat(r21.evidence().get("deltaMin")).isEqualTo(2);
        assertThat(r21.evidence().get("thresholdMin")).isEqualTo(10);
        assertThat(r21.evidence().get("actualMode")).isEqualTo("WALKING");
        assertThat(r21.evidence().get("actualLeg")).isEqualTo("陈家祠→永庆坊");
    }

    @Test
    void r21WarnsWhenDeltaExceeds10Minutes() {
        Finding r21 = r21(10, 32, false);
        assertThat(r21.level()).isEqualTo(FindingLevel.WARN);
        assertThat(r21.penalty()).isEqualTo(4);
        assertThat(r21.evidence().get("deltaMin")).isEqualTo(22);
        assertThat(r21.suggestion())
                .contains("「陈家祠→永庆坊」声明通勤 10 分钟、实算 32 分钟")
                .contains("偏差 22 分钟超过阈值 10 分钟");
    }

    @Test
    void r21IsNaWithoutDeclaration() {
        Finding r21 = r21(null, 32, false);
        assertThat(r21.level()).isEqualTo(FindingLevel.NA);
        assertThat(r21.penalty()).isZero();
        assertThat(r21.evidence().get("reason")).isEqualTo("NO_DECLARATION");
        assertThat(r21.evidence()).containsKey("declaredCommuteMin");
    }

    @Test
    void r21IsUnknownWithReasonWhenPathFails() {
        Finding r21 = r21(30, 32, true);
        assertThat(r21.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r21.evidence().get("unknownReason")).isEqualTo("AMAP_TIMEOUT");
        assertThat(r21.evidence().get("attempts")).isEqualTo(3);
        assertThat(r21.evidence().get("actualMode")).isEqualTo("WALKING");
        assertThat(r21.suggestion()).contains("「陈家祠→永庆坊」路径暂不可用").contains("高德接口超时");
    }

    @Test
    void r22PassesWhenRequestedAtOrAfterEarliest() {
        Finding atEarliest = r22(LocalTime.of(11, 11), false);
        assertThat(atEarliest.level()).isEqualTo(FindingLevel.PASS);
        assertThat(atEarliest.evidence().get("requestedStartTime")).isEqualTo("11:11");
        assertThat(atEarliest.evidence().get("earliestStartTime")).isEqualTo("11:11");

        Finding later = r22(LocalTime.of(11, 30), false);
        assertThat(later.level()).isEqualTo(FindingLevel.PASS);
    }

    @Test
    void r22FailsWhenRequestedBeforeEarliest() {
        Finding r22 = r22(LocalTime.of(11, 10), false);
        assertThat(r22.level()).isEqualTo(FindingLevel.FAIL);
        assertThat(r22.penalty()).isEqualTo(12);
        assertThat(r22.evidence().get("requestedStartTime")).isEqualTo("11:10");
        assertThat(r22.evidence().get("earliestStartTime")).isEqualTo("11:11");
        assertThat(r22.suggestion())
                .contains("「永庆坊」请求时刻 11:10 早于最早可行时刻 11:11")
                .contains("推迟请求时刻");
    }

    @Test
    void r22IsNaWithoutRequest() {
        Finding r22 = r22(null, false);
        assertThat(r22.level()).isEqualTo(FindingLevel.NA);
        assertThat(r22.evidence().get("reason")).isEqualTo("NO_REQUEST");
        assertThat(r22.evidence().get("earliestStartTime")).isEqualTo("11:11");
    }

    @Test
    void r22IsUnknownWithReasonWhenPathFails() {
        Finding r22 = r22(LocalTime.of(11, 30), true);
        assertThat(r22.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r22.evidence().get("unknownReason")).isEqualTo("AMAP_TIMEOUT");
        assertThat(r22.evidence().get("attempts")).isEqualTo(3);
        assertThat(r22.evidence().get("earliestStartTime")).isNull();
    }

    @Test
    void switchesSuppressR21AndR22Independently() {
        EngineConfig noR21 = config(false, true);
        assertThat(find(findings(noR21, 30, 32, LocalTime.of(11, 30), false), RuleCode.R2_1))
                .isNull();
        assertThat(find(findings(noR21, 30, 32, LocalTime.of(11, 30), false), RuleCode.R2_2))
                .isNotNull();

        EngineConfig noR22 = config(true, false);
        assertThat(find(findings(noR22, 30, 32, LocalTime.of(11, 30), false), RuleCode.R2_2))
                .isNull();
        assertThat(find(findings(noR22, 30, 32, LocalTime.of(11, 30), false), RuleCode.R2_1))
                .isNotNull();
    }

    // ------------------------------------------------------------ 夹具

    private static Finding r21(Integer declared, int actualCommute, boolean pathFailure) {
        List<Finding> findings = findings(EngineConfig.defaults(),
                declared, actualCommute, null, pathFailure);
        return find(findings, RuleCode.R2_1);
    }

    private static Finding r22(LocalTime requested, boolean pathFailure) {
        List<Finding> findings = findings(EngineConfig.defaults(),
                null, 19, requested, pathFailure);
        return find(findings, RuleCode.R2_2);
    }

    private static List<Finding> findings(EngineConfig config, Integer declared,
                                          int actualCommute, LocalTime requested,
                                          boolean pathFailure) {
        RuleDataProvider provider = provider(32, actualCommute, pathFailure);
        TripInput trip = trip(declared, requested);
        ScheduleResult schedule = new ScheduleEngine(config, provider).schedule(trip);
        return new R2Rule(config).validate(trip, schedule, provider);
    }

    /** R2.1/R2.2 按项产出；测试关注第 2 项（第 1 项为 N/A 或不同声明）。 */
    private static Finding find(List<Finding> findings, RuleCode ruleCode) {
        return findings.stream()
                .filter(f -> f.ruleCode() == ruleCode)
                .filter(f -> f.itemRef() != null && Integer.valueOf(2).equals(f.itemRef().orderNo()))
                .findFirst()
                .orElse(null);
    }

    private static EngineConfig config(boolean r21, boolean r22) {
        EngineConfig d = EngineConfig.defaults();
        return new EngineConfig(
                d.easyBudgetMinutes(), d.standardBudgetMinutes(), d.compactBudgetMinutes(),
                d.defaultBufferMin(), d.fallbackDurationMin(),
                d.detourThreshold(), d.coverageThreshold(),
                d.rulesetVersion(), d.ruleVersion(),
                d.similarityThreshold(), d.commuteDeviationThreshold(),
                d.ruleR11Enabled(), d.ruleR12Enabled(), r21, r22,
                // 阶段五 5.3 新增字段，一律沿用默认值
                d.ruleR31Enabled(), d.ruleR32Enabled(), d.ruleR41Enabled(),
                d.ruleR42Enabled(), d.ruleW1Enabled(), d.maxItemsPerDay(),
                d.maxDays(), d.defaultDayStart());
    }

    private static TripInput trip(Integer declared, LocalTime requested) {
        PlanItem first = item(1, "陈家祠", null, null);
        PlanItem second = item(2, "永庆坊", declared, requested);
        DayPlan day = new DayPlan(1, LocalDate.of(2026, 12, 12), LocalTime.of(9, 0),
                List.of(first, second));
        return new TripInput(1L, "广州", "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", ORIGIN_LNG, ORIGIN_LAT), "TRANSIT", List.of(day));
    }

    private static PlanItem item(int orderNo, String name, Integer declared, LocalTime requested) {
        return new PlanItem((long) orderNo, orderNo, "P" + orderNo, name, 113.3, 23.1,
                "test", null, null, null, "fallback_rule", "UNKNOWN",
                requested, declared, 10, "WALKING", false, false, List.of());
    }

    private static RuleDataProvider provider(int firstLeg, int secondLeg, boolean pathFailure) {
        return new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of(new CategoryRule(1L, "test", "test", 60, "INDOOR", 100, 90));
            }

            @Override
            public PoiKnowledge knowledgeOf(PlanItem item) {
                return null;
            }

            @Override
            public OpenPeriodInfo openPeriodOf(PlanItem item, LocalDate date) {
                return null;
            }

            @Override
            public Integer commuteMinutes(TripInput trip, DayPlan day,
                                          PlanItem previous, PlanItem current) {
                return previous == null ? firstLeg : secondLeg;
            }

            @Override
            public CommuteOutcome commuteOutcome(TripInput trip, DayPlan day,
                                                 PlanItem previous, PlanItem current) {
                if (pathFailure && previous != null) {
                    return CommuteOutcome.failed(UnknownReason.AMAP_TIMEOUT);
                }
                return CommuteOutcome.ok(previous == null ? firstLeg : secondLeg);
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                return PoiLookup.unsupported();
            }

            @Override
            public boolean supportsNetworkRules() {
                return true;
            }
        };
    }
}
