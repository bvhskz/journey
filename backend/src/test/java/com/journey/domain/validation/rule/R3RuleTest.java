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

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.journey.domain.validation.ValidationFixtures.DATE;
import static com.journey.domain.validation.ValidationFixtures.data;
import static com.journey.domain.validation.ValidationFixtures.dayFindingOf;
import static com.journey.domain.validation.ValidationFixtures.item;
import static com.journey.domain.validation.ValidationFixtures.trip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * R3.1 绕行指数与 R3.2 折返检测的分支覆盖。
 */
class R3RuleTest {

    private final ValidationEngine engine = new ValidationEngine();

    private record Case(String name, TripInput trip, ValidationFixtures.FakeData data,
                        FindingLevel level, String reason) {
    }

    // ------------------------------------------------------------ R3.1

    static Stream<Arguments> r31Cases() {
        PlanItem a = item(1, "A", 0, 0).build();
        PlanItem b = item(2, "B", 0.01, 0).build();
        PlanItem c = item(3, "C", 0.02, 0).build();
        PlanItem missing = item(3, "C").build();
        // 人为绕行顺序：A → C → B（orderNo 与列表顺序一致）
        PlanItem a1 = item(1, "A", 0, 0).build();
        PlanItem c2 = item(2, "C", 0.02, 0).build();
        PlanItem b3 = item(3, "B", 0.01, 0).build();

        return Stream.of(
                Arguments.of(new Case("NA: 空日",
                        trip().day(1, DATE, java.time.LocalTime.of(9, 0), List.of()).build(),
                        data(), FindingLevel.NA, "LESS_THAN_3_POINTS")),
                Arguments.of(new Case("NA: 仅 1 个点",
                        trip(a), data(), FindingLevel.NA, "LESS_THAN_3_POINTS")),
                Arguments.of(new Case("NA: 仅 2 个点",
                        trip(a, b), data(), FindingLevel.NA, "LESS_THAN_3_POINTS")),
                Arguments.of(new Case("unknown: 缺坐标",
                        trip(a, b, missing), data(), FindingLevel.UNKNOWN, "MISSING_COORDINATES")),
                Arguments.of(new Case("pass: 顺序接近最优",
                        trip(a, b, c), data(), FindingLevel.PASS, null)),
                Arguments.of(new Case("warn: 人为绕行顺序",
                        trip(a1, c2, b3), data(), FindingLevel.WARN, null)),
                Arguments.of(new Case("pass: 所有点重合时指数兜底为 1",
                        trip(item(1, "A", 0, 0).build(), item(2, "B", 0, 0).build(),
                                item(3, "C", 0, 0).build()), data(), FindingLevel.PASS, null))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r31Cases")
    void r31Branch(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = dayFindingOf(result.findings(), RuleCode.R3_1, 1);

        assertThat(finding.level()).isEqualTo(testCase.level());
        if (testCase.reason() != null) {
            assertThat(finding.evidence()).containsEntry("reason", testCase.reason());
        }
    }

    @ParameterizedTest(name = "detour index >= 1: {0}")
    @MethodSource("r31IndexCases")
    void r31IndexIsNeverBelowOne(TripInput trip) {
        ValidationResult result = engine.validate(trip, data());
        Finding finding = dayFindingOf(result.findings(), RuleCode.R3_1, 1);

        if (finding.level() != FindingLevel.NA && finding.level() != FindingLevel.UNKNOWN) {
            assertThat((Double) finding.evidence().get("index")).isGreaterThanOrEqualTo(1.0);
            assertThat(finding.evidence()).containsKeys("actual", "best");
        }
    }

    static Stream<Arguments> r31IndexCases() {
        PlanItem a = item(1, "A", 0, 0).build();
        PlanItem b = item(2, "B", 0.01, 0).build();
        PlanItem c = item(3, "C", 0.02, 0).build();
        PlanItem a1 = item(1, "A", 0, 0).build();
        PlanItem c2 = item(2, "C", 0.02, 0).build();
        PlanItem b3 = item(3, "B", 0.01, 0).build();
        return Stream.of(Arguments.of(trip(a, b, c)), Arguments.of(trip(a1, c2, b3)));
    }

    @Test
    void r31WarnCarriesIndexAboveThresholdAndPenalty() {
        PlanItem a1 = item(1, "A", 0, 0).build();
        PlanItem c2 = item(2, "C", 0.02, 0).build();
        PlanItem b3 = item(3, "B", 0.01, 0).build();

        Finding finding = dayFindingOf(engine.validate(trip(a1, c2, b3), data()).findings(),
                RuleCode.R3_1, 1);

        assertThat(finding.level()).isEqualTo(FindingLevel.WARN);
        assertThat((Double) finding.evidence().get("index")).isGreaterThan(1.20);
        assertThat(finding.penalty()).isEqualTo(5);
        assertThat(finding.suggestion())
                .contains("第 1 天绕行指数")
                .contains("超过阈值 1.2")
                .contains("实际")
                .contains("最优")
                .contains("调整当天顺序");
    }

    // ------------------------------------------------------------ R3.2

    static Stream<Arguments> r32Cases() {
        PlanItem a = item(1, "A", 0, 0).build();
        PlanItem b = item(2, "B", 0.01, 0).build();
        PlanItem c = item(3, "C", 0.02, 0).build();
        PlanItem a3 = item(3, "A", 0.02, 0).build();
        PlanItem a2 = item(2, "A", 0.01, 0).build();

        return Stream.of(
                Arguments.of(new Case("NA: 仅 2 个点",
                        trip(a, b), data(), FindingLevel.NA, "LESS_THAN_3_POINTS")),
                Arguments.of(new Case("pass: A→B→C 无折返",
                        trip(a, b, c), data(), FindingLevel.PASS, null)),
                Arguments.of(new Case("warn: A→B→A 折返",
                        trip(a, b, a3), data(), FindingLevel.WARN, null)),
                Arguments.of(new Case("pass: A→A→A 不算 A→B→A",
                        trip(item(1, "A", 0, 0).build(), a2, a3), data(), FindingLevel.PASS, null)),
                Arguments.of(new Case("warn: 无 POI ID 时按规范化名称识别",
                        trip(item(1, "陈家祠", 0, 0).build(),
                                item(2, "广州塔", 0.01, 0).build(),
                                item(3, " 陈家祠 ", 0.02, 0).build()),
                        data(), FindingLevel.WARN, null))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r32Cases")
    void r32Branch(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = dayFindingOf(result.findings(), RuleCode.R3_2, 1);

        assertThat(finding.level()).isEqualTo(testCase.level());
        if (testCase.reason() != null) {
            assertThat(finding.evidence()).containsEntry("reason", testCase.reason());
        }
    }

    @Test
    void r32WarnCarriesTripletPositions() {
        PlanItem a = item(1, "A", 0, 0).build();
        PlanItem b = item(2, "B", 0.01, 0).build();
        PlanItem a3 = item(3, "A", 0.02, 0).build();

        Finding finding = dayFindingOf(engine.validate(trip(a, b, a3), data()).findings(),
                RuleCode.R3_2, 1);

        assertThat(finding.level()).isEqualTo(FindingLevel.WARN);
        assertThat(finding.penalty()).isEqualTo(3);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> triplets = (List<Map<String, Object>>) finding.evidence().get("triplets");
        assertThat(triplets).hasSize(1);
        assertThat(triplets.get(0)).containsEntry("positions", List.of(1, 2, 3));
        assertThat(finding.suggestion())
                .contains("第 1 天存在 A→B→A 折返")
                .contains("「A」")
                .contains("位置 1、2、3 项")
                .contains("调整顺序");
    }
}
