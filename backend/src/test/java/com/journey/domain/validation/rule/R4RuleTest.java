package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.engine.ValidationResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

import static com.journey.domain.validation.ValidationFixtures.DATE;
import static com.journey.domain.validation.ValidationFixtures.data;
import static com.journey.domain.validation.ValidationFixtures.dayFindingOf;
import static com.journey.domain.validation.ValidationFixtures.item;
import static com.journey.domain.validation.ValidationFixtures.trip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * R4.1 偏好覆盖与 R4.2 预算区间的分支覆盖。
 */
class R4RuleTest {

    private final ValidationEngine engine = new ValidationEngine();

    private record Case(String name, TripInput trip, ValidationFixtures.FakeData data,
                        FindingLevel level, String reason) {
    }

    // ------------------------------------------------------------ R4.1

    static Stream<Arguments> r41Cases() {
        PlanItem museum = item(1, "陈家祠", 113.0, 23.0).build();
        PlanItem garden = item(2, "越秀公园", 113.1, 23.0).build();

        return Stream.of(
                new Case("NA: 无偏好",
                        trip(museum), data(), FindingLevel.NA, "NO_PREFERENCES"),

                new Case("pass: 覆盖率恰为阈值 0.50（边界）",
                        trip().tags("博物馆", "园林").day(List.of(museum)).build(),
                        data().tags("陈家祠", "博物馆"),
                        FindingLevel.PASS, null),

                new Case("warn: 覆盖率为 0",
                        trip().tags("博物馆").day(List.of(museum)).build(),
                        data(), FindingLevel.WARN, null),

                new Case("pass: 两项偏好全部命中",
                        trip().tags("博物馆", "园林").day(List.of(museum, garden)).build(),
                        data().tags("陈家祠", "博物馆").tags("越秀公园", "园林"),
                        FindingLevel.PASS, null)
        ).map(Arguments::of);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r41Cases")
    void r41Branch(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = tripFinding(result.findings(), RuleCode.R4_1);

        assertThat(finding.level()).isEqualTo(testCase.level());
        if (testCase.reason() != null) {
            assertThat(finding.evidence()).containsEntry("reason", testCase.reason());
        }
        assertThat(finding.itemRef()).isNull();
    }

    @Test
    void r41CoverageBoundaryAndEvidence() {
        TripInput trip = trip().tags("博物馆", "园林")
                .day(List.of(item(1, "陈家祠", 113.0, 23.0).build())).build();
        ValidationFixtures.FakeData data = data().tags("陈家祠", "博物馆");

        Finding finding = tripFinding(engine.validate(trip, data).findings(), RuleCode.R4_1);

        assertThat(finding.level()).isEqualTo(FindingLevel.PASS);
        assertThat(finding.evidence()).containsEntry("coverage", 0.5);
        assertThat(finding.evidence()).containsEntry("threshold", 0.50);
        assertThat(finding.evidence().get("hitTags")).isEqualTo(List.of("博物馆"));
        assertThat(finding.evidence().get("missedTags")).isEqualTo(List.of("园林"));
    }

    @Test
    void r41WarnBelowThresholdCarriesPenalty() {
        TripInput trip = trip().tags("博物馆", "园林")
                .day(List.of(item(1, "陈家祠", 113.0, 23.0).build())).build();

        Finding finding = tripFinding(engine.validate(trip, data()).findings(), RuleCode.R4_1);

        assertThat(finding.level()).isEqualTo(FindingLevel.WARN);
        assertThat(finding.penalty()).isEqualTo(3);
        assertThat(finding.suggestion())
                .contains("偏好覆盖 0%")
                .contains("命中 0/2")
                .contains("未覆盖「博物馆、园林」")
                .contains("补充对应标签的 POI");
    }

    @Test
    void r41NormalizesWhitespaceAndCase() {
        TripInput trip = trip().tags(" 博物馆 ")
                .day(List.of(item(1, "陈家祠", 113.0, 23.0).tags("博物馆").build())).build();

        Finding finding = tripFinding(engine.validate(trip, data()).findings(), RuleCode.R4_1);

        assertThat(finding.level()).isEqualTo(FindingLevel.PASS);
        assertThat(finding.evidence()).containsEntry("coverage", 1.0);
    }

    // ------------------------------------------------------------ R4.2

    static Stream<Arguments> r42Cases() {
        PlanItem chen = item(1, "陈家祠", 113.0, 23.0).build();

        return Stream.of(
                Arguments.of(new Case("NA: 空日",
                        trip().day(1, DATE, LocalTime.of(9, 0), List.of()).build(),
                        data(), FindingLevel.NA, "EMPTY_DAY")),

                Arguments.of(new Case("unknown: 价格缺失",
                        trip(chen), data().missingPrice("陈家祠"),
                        FindingLevel.UNKNOWN, "PRICE_MISSING")),

                Arguments.of(new Case("pass: 人均落在预算区间内",
                        trip(chen), data(), FindingLevel.PASS, null)),

                Arguments.of(new Case("warn: 人均低于预算下限",
                        trip().budget(200, 300).day(List.of(chen)).build(),
                        data(), FindingLevel.WARN, null)),

                Arguments.of(new Case("warn: 人均高于预算上限",
                        trip().budget(0, 100).day(List.of(chen)).build(),
                        data(), FindingLevel.WARN, null)),

                Arguments.of(new Case("pass: 人均恰等于预算下限（边界）",
                        trip().budget(150, 300).day(List.of(chen)).build(),
                        data(), FindingLevel.PASS, null)),

                Arguments.of(new Case("pass: 人均恰等于预算上限（边界）",
                        trip().budget(100, 150).day(List.of(chen)).build(),
                        data(), FindingLevel.PASS, null))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r42Cases")
    void r42Branch(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = dayFindingOf(result.findings(), RuleCode.R4_2, 1);

        assertThat(finding.level()).isEqualTo(testCase.level());
        if (testCase.reason() != null) {
            assertThat(finding.evidence()).containsEntry("reason", testCase.reason());
        }
    }

    @Test
    void r42SumsMidpointsAcrossItems() {
        TripInput trip = trip().budget(100, 300)
                .day(List.of(
                        item(1, "A", 113.0, 23.0).build(),
                        item(2, "B", 113.1, 23.0).build())).build();

        Finding finding = dayFindingOf(engine.validate(trip, data()).findings(), RuleCode.R4_2, 1);

        assertThat(finding.level()).isEqualTo(FindingLevel.PASS);
        assertThat(finding.evidence()).containsEntry("perCapita", new BigDecimal("300.00"));
    }

    @Test
    void r42WarnCarriesPenalty() {
        TripInput trip = trip().budget(100, 299)
                .day(List.of(
                        item(1, "A", 113.0, 23.0).build(),
                        item(2, "B", 113.1, 23.0).build())).build();

        Finding finding = dayFindingOf(engine.validate(trip, data()).findings(), RuleCode.R4_2, 1);

        assertThat(finding.level()).isEqualTo(FindingLevel.WARN);
        assertThat(finding.penalty()).isEqualTo(4);
        assertThat(finding.suggestion())
                .contains("第 1 天人均估算 300 元")
                .contains("超出预算区间 100–299 元")
                .contains("调整当日项目组合");
    }

    private static Finding tripFinding(List<Finding> findings, RuleCode ruleCode) {
        return findings.stream()
                .filter(f -> f.ruleCode() == ruleCode)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No " + ruleCode + " finding"));
    }
}
