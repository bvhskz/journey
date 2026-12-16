package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.validation.data.CategoryRule;
import com.journey.domain.validation.data.OpenPeriodInfo;
import com.journey.domain.validation.data.PoiKnowledge;
import com.journey.domain.validation.data.PoiLookup;
import com.journey.domain.validation.data.RuleDataProvider;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.model.DayPlan;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.Origin;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 阶段三 3.5：R1.1 存在性 / R1.2 城市归属分支与 unknown 原因码。
 */
class R1RuleTest {

    private static final String CITY = "广州";

    @Test
    void exactNamePassesR11AndSameCityPassesR12() {
        TripInput trip = trip(item("陈家祠"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("陈家祠", "广州")));

        List<Finding> findings = new R1Rule(EngineConfig.defaults())
                .validate(trip, provider(lookup));

        Finding r11 = finding(findings, RuleCode.R1_1);
        assertThat(r11.level()).isEqualTo(FindingLevel.PASS);
        assertThat(r11.penalty()).isZero();
        assertThat((Double) r11.evidence().get("similarity")).isCloseTo(1.0, within(0.0001));
        assertThat(r11.evidence().get("candidateName")).isEqualTo("陈家祠");

        Finding r12 = finding(findings, RuleCode.R1_2);
        assertThat(r12.level()).isEqualTo(FindingLevel.PASS);
        assertThat(r12.evidence().get("candidateCity")).isEqualTo("广州");
        assertThat(r12.evidence().get("tripCity")).isEqualTo("广州");
    }

    @Test
    void lowSimilarityFailsR11WithPenalty18() {
        TripInput trip = trip(item("光孝寺"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("六榕寺", "广州")));

        List<Finding> findings = new R1Rule(EngineConfig.defaults())
                .validate(trip, provider(lookup));

        Finding r11 = finding(findings, RuleCode.R1_1);
        assertThat(r11.level()).isEqualTo(FindingLevel.FAIL);
        assertThat(r11.penalty()).isEqualTo(18);
        assertThat((Double) r11.evidence().get("similarity")).isCloseTo(0.556, within(0.001));
        assertThat(r11.suggestion())
                .contains("疑似虚构 POI「光孝寺」")
                .contains("最高相似度 0.556")
                .contains("阈值 0.6");
        // R1.2 仍独立按城市判定
        assertThat(finding(findings, RuleCode.R1_2).level()).isEqualTo(FindingLevel.PASS);
    }

    @Test
    void searchFailureMakesBothR11AndR12UnknownWithReason() {
        TripInput trip = trip(item("广州塔"));
        List<Finding> findings = new R1Rule(EngineConfig.defaults())
                .validate(trip, provider(PoiLookup.failed(UnknownReason.AMAP_QUOTA)));

        Finding r11 = finding(findings, RuleCode.R1_1);
        assertThat(r11.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r11.penalty()).isZero();
        assertThat(r11.evidence().get("unknownReason")).isEqualTo("AMAP_QUOTA");
        assertThat(r11.evidence().get("attempts")).isEqualTo(3);
        assertThat(r11.suggestion()).contains("「广州塔」检索失败").contains("高德配额用尽");

        Finding r12 = finding(findings, RuleCode.R1_2);
        assertThat(r12.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r12.evidence().get("unknownReason")).isEqualTo("AMAP_QUOTA");
        assertThat(r12.suggestion()).contains("城市归属暂无法判定");
    }

    @Test
    void rateLimitedReasonIsPropagated() {
        TripInput trip = trip(item("广州塔"));
        List<Finding> findings = new R1Rule(EngineConfig.defaults())
                .validate(trip, provider(PoiLookup.failed(UnknownReason.RATE_LIMITED)));

        assertThat(finding(findings, RuleCode.R1_1).evidence().get("unknownReason"))
                .isEqualTo("RATE_LIMITED");
    }

    // ------------------------------------------------------------ 别名精确匹配

    private static final Set<String> CHENJIANCI_NAMES =
            Set.of("广东民间工艺博物馆", "陈家祠", "陈氏书院");
    private static final String CHENJIANCI_ID = "P1";

    @Test
    void aliasCanonicalNamePassesEvenWhenJwIsZero() {
        TripInput trip = trip(item("广东民间工艺博物馆"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("陈家祠", "广州")));

        Finding r11 = finding(new R1Rule(EngineConfig.defaults())
                        .validate(trip, provider(lookup, CHENJIANCI_ID, CHENJIANCI_NAMES,
                                "广东民间工艺博物馆")),
                RuleCode.R1_1);

        assertThat(r11.level()).isEqualTo(FindingLevel.PASS);
        assertThat(r11.penalty()).isZero();
        assertThat(r11.evidence().get("similarity")).isEqualTo(0.0);
        assertThat(r11.evidence().get("matchSource")).isEqualTo("ALIAS");
        assertThat(r11.evidence().get("canonicalName")).isEqualTo("广东民间工艺博物馆");
    }

    @Test
    void aliasInputNamePassesAndKeepsTopCandidates() {
        TripInput trip = trip(item("　陈家祠　"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("广东民间工艺博物馆", "广州")));

        Finding r11 = finding(new R1Rule(EngineConfig.defaults())
                        .validate(trip, provider(lookup, CHENJIANCI_ID, CHENJIANCI_NAMES,
                                "广东民间工艺博物馆")),
                RuleCode.R1_1);

        assertThat(r11.level()).isEqualTo(FindingLevel.PASS);
        assertThat(r11.evidence().get("matchSource")).isEqualTo("ALIAS");
        assertThat(r11.evidence().get("candidateName")).isEqualTo("广东民间工艺博物馆");
        assertThat(r11.evidence()).containsKey("topCandidates");
    }

    @Test
    void fakeNameWithRealIdStillFails() {
        TripInput trip = trip(item("不存在的POI_XYZ"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("陈家祠", "广州")));

        Finding r11 = finding(new R1Rule(EngineConfig.defaults())
                        .validate(trip, provider(lookup, CHENJIANCI_ID, CHENJIANCI_NAMES,
                                "广东民间工艺博物馆")),
                RuleCode.R1_1);

        assertThat(r11.level()).isEqualTo(FindingLevel.FAIL);
        assertThat(r11.penalty()).isEqualTo(18);
        assertThat(r11.evidence()).doesNotContainKey("matchSource");
        assertThat(r11.evidence()).doesNotContainKey("aliasMatch");
    }

    @Test
    void cityMismatchWarnsR12() {
        TripInput trip = trip(item("广州塔"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("广州塔", "佛山")));

        Finding r12 = finding(new R1Rule(EngineConfig.defaults()).validate(trip, provider(lookup)),
                RuleCode.R1_2);
        assertThat(r12.level()).isEqualTo(FindingLevel.WARN);
        assertThat(r12.penalty()).isEqualTo(5);
        assertThat(r12.evidence().get("candidateCity")).isEqualTo("佛山");
        assertThat(r12.evidence().get("tripCity")).isEqualTo("广州");
        assertThat(r12.suggestion())
                .contains("候选 POI「广州塔」位于佛山")
                .contains("与行程目的地广州不一致")
                .contains("替换为广州的同类地点");
    }

    @Test
    void citySuffixIsTolerated() {
        TripInput trip = trip(item("广州塔"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("广州塔", "广州市")));

        Finding r12 = finding(new R1Rule(EngineConfig.defaults()).validate(trip, provider(lookup)),
                RuleCode.R1_2);
        assertThat(r12.level()).isEqualTo(FindingLevel.PASS);
    }

    @Test
    void switchesSuppressFindingsIndependently() {
        TripInput trip = trip(item("陈家祠"));
        PoiLookup lookup = PoiLookup.found(List.of(candidate("陈家祠", "广州")));

        assertThat(new R1Rule(config(false, false)).validate(trip, provider(lookup))).isEmpty();
        assertThat(new R1Rule(config(false, true)).validate(trip, provider(lookup)))
                .extracting(Finding::ruleCode)
                .containsExactly(RuleCode.R1_2);
        assertThat(new R1Rule(config(true, false)).validate(trip, provider(lookup)))
                .extracting(Finding::ruleCode)
                .containsExactly(RuleCode.R1_1);
    }

    @Test
    void unsupportedLookupProducesNoFindings() {
        TripInput trip = trip(item("陈家祠"));
        assertThat(new R1Rule(EngineConfig.defaults())
                .validate(trip, provider(PoiLookup.unsupported()))).isEmpty();
    }

    @Test
    void r12NoCandidateIsUnknownWithSuggestion() {
        Finding r12 = finding(new R1Rule(EngineConfig.defaults())
                        .validate(trip(item("广州塔")), provider(PoiLookup.found(List.of()))),
                RuleCode.R1_2);

        assertThat(r12.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r12.penalty()).isZero();
        assertThat(r12.evidence()).containsEntry("reason", "NO_CANDIDATE");
        assertThat(r12.suggestion()).contains("未检索到「广州塔」的候选 POI").contains("手动补充城市信息");
    }

    @Test
    void r12MissingCandidateCityIsUnknownWithSuggestion() {
        PoiLookup lookup = PoiLookup.found(List.of(new PoiCandidate(
                "P1", "广州塔", null, null, null, 113.3, 23.1, null, null, null)));

        Finding r12 = finding(new R1Rule(EngineConfig.defaults())
                .validate(trip(item("广州塔")), provider(lookup)), RuleCode.R1_2);

        assertThat(r12.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r12.evidence()).containsEntry("reason", "MISSING_CANDIDATE_CITY");
        assertThat(r12.suggestion()).contains("候选 POI「广州塔」缺少城市信息");
    }

    @Test
    void r12MissingDestinationIsUnknownWithSuggestion() {
        PoiLookup lookup = PoiLookup.found(List.of(candidate("广州塔", "广州")));
        DayPlan day = new DayPlan(1, LocalDate.of(2026, 12, 12), LocalTime.of(9, 0),
                List.of(item("广州塔")));
        TripInput trip = new TripInput(1L, null, "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", 113.269, 22.988), "TRANSIT", List.of(day));

        Finding r12 = finding(new R1Rule(EngineConfig.defaults())
                .validate(trip, provider(lookup)), RuleCode.R1_2);

        assertThat(r12.level()).isEqualTo(FindingLevel.UNKNOWN);
        assertThat(r12.evidence()).containsEntry("reason", "MISSING_DESTINATION");
        assertThat(r12.suggestion()).contains("未填写目的地城市");
    }

    @Test
    void timeoutReasonLabelIsChinese() {
        Finding r11 = finding(new R1Rule(EngineConfig.defaults())
                        .validate(trip(item("广州塔")),
                                provider(PoiLookup.failed(UnknownReason.AMAP_TIMEOUT))),
                RuleCode.R1_1);

        assertThat(r11.evidence().get("unknownReason")).isEqualTo("AMAP_TIMEOUT");
        assertThat(r11.suggestion()).contains("高德接口超时");
    }

    // ------------------------------------------------------------ 夹具

    private static Finding finding(List<Finding> findings, RuleCode ruleCode) {
        return findings.stream()
                .filter(f -> f.ruleCode() == ruleCode)
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少 finding: " + ruleCode));
    }

    private static EngineConfig config(boolean r11, boolean r12) {
        EngineConfig d = EngineConfig.defaults();
        return new EngineConfig(
                d.easyBudgetMinutes(), d.standardBudgetMinutes(), d.compactBudgetMinutes(),
                d.defaultBufferMin(), d.fallbackDurationMin(),
                d.detourThreshold(), d.coverageThreshold(),
                d.rulesetVersion(), d.ruleVersion(),
                d.similarityThreshold(), d.commuteDeviationThreshold(),
                r11, r12, d.ruleR21Enabled(), d.ruleR22Enabled(),
                d.ruleR31Enabled(), d.ruleR32Enabled(), d.ruleR41Enabled(),
                d.ruleR42Enabled(), d.ruleW1Enabled(), d.maxItemsPerDay(),
                d.maxDays(), d.defaultDayStart());
    }

    private static TripInput trip(PlanItem item) {
        DayPlan day = new DayPlan(1, LocalDate.of(2026, 12, 12), LocalTime.of(9, 0), List.of(item));
        return new TripInput(1L, CITY, "STANDARD", 100, 300, List.of(),
                new Origin("广州南站", 113.269, 22.988), "TRANSIT", List.of(day));
    }

    private static PlanItem item(String name) {
        return new PlanItem(null, 1, "P1", name, 113.3, 23.1,
                null, null, null, 60, "fallback_rule", "UNKNOWN",
                null, null, 10, "TRANSIT", false, false, List.of());
    }

    private static PoiCandidate candidate(String name, String city) {
        return new PoiCandidate("P1", name, null, city, null,
                113.3, 23.1, null, null, null);
    }

    private static RuleDataProvider provider(PoiLookup lookup) {
        return provider(lookup, null, Set.of(), null);
    }

    private static RuleDataProvider provider(PoiLookup lookup, String amapPoiId,
                                             Set<String> aliases, String canonicalName) {
        return new RuleDataProvider() {
            @Override
            public List<CategoryRule> categoryRules() {
                return List.of();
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
                return 0;
            }

            @Override
            public PoiLookup poiLookupOf(TripInput trip, PlanItem item) {
                return lookup;
            }

            @Override
            public Set<String> aliasesOf(String id) {
                return amapPoiId != null && amapPoiId.equals(id) ? aliases : Set.of();
            }

            @Override
            public String canonicalNameOf(String id) {
                return amapPoiId != null && amapPoiId.equals(id) ? canonicalName : null;
            }

            @Override
            public boolean supportsNetworkRules() {
                return true;
            }
        };
    }
}
