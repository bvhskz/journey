package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.data.OpenSegment;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.engine.ValidationResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalTime;
import java.util.List;
import java.util.stream.Stream;

import static com.journey.domain.validation.ValidationFixtures.DATE;
import static com.journey.domain.validation.ValidationFixtures.data;
import static com.journey.domain.validation.ValidationFixtures.item;
import static com.journey.domain.validation.ValidationFixtures.trip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * R2.3 / R2.4 全判定分支（表驱动）。
 */
class R2RuleTest {

    private final ValidationEngine engine = new ValidationEngine();

    private record Case(String name, TripInput trip, ValidationFixtures.FakeData data,
                        FindingLevel level, String reason) {
    }

    // ------------------------------------------------------------ R2.3

    static Stream<Arguments> r23Cases() {
        PlanItem chen = item(1, "陈家祠", 113.0, 23.0).durationMin(60).build();

        return Stream.of(
                Arguments.of(new Case("pass: 整段落在开放段内",
                        trip(chen), data(), FindingLevel.PASS, null)),

                Arguments.of(new Case("fail: 闭馆日",
                        trip(chen), data().closed("陈家祠", DATE), FindingLevel.FAIL, null)),

                Arguments.of(new Case("fail: 结束时刻超过闭馆",
                        trip(chen),
                        data().open("陈家祠", DATE,
                                new OpenSegment(LocalTime.of(9, 0), LocalTime.of(10, 0), LocalTime.of(9, 50))),
                        FindingLevel.FAIL, null)),

                Arguments.of(new Case("fail: 开始晚于 lastEntry（未超过闭馆）",
                        trip(item(1, "陈家祠", 113.0, 23.0).durationMin(30)
                                .requestedStartTime("16:30").build()),
                        data().open("陈家祠", DATE,
                                new OpenSegment(LocalTime.of(9, 0), LocalTime.of(17, 0), LocalTime.of(16, 0))),
                        FindingLevel.FAIL, null)),

                Arguments.of(new Case("fail: 跨午休两段不许拼接",
                        trip().day(1, DATE, LocalTime.of(11, 0), List.of(
                                item(1, "陈家祠", 113.0, 23.0).durationMin(120)
                                        .bufferMin(0).build()))
                                .build(),
                        data().defaultCommute(0).open("陈家祠", DATE,
                                new OpenSegment(LocalTime.of(9, 0), LocalTime.of(12, 0), LocalTime.of(11, 30)),
                                new OpenSegment(LocalTime.of(14, 0), LocalTime.of(17, 0), LocalTime.of(16, 30))),
                        FindingLevel.FAIL, null)),

                Arguments.of(new Case("pass: lastEntry 为空按闭馆时刻处理",
                        trip().day(1, DATE, LocalTime.of(16, 0), List.of(
                                item(1, "陈家祠", 113.0, 23.0).durationMin(60)
                                        .bufferMin(0).build()))
                                .build(),
                        data().defaultCommute(0).open("陈家祠", DATE,
                                new OpenSegment(LocalTime.of(9, 0), LocalTime.of(17, 0), null)),
                        FindingLevel.PASS, null)),

                Arguments.of(new Case("unknown: 缺开放数据",
                        trip(chen), data().noOpenData("陈家祠"),
                        FindingLevel.UNKNOWN, "NO_OPEN_PERIOD")),

                Arguments.of(new Case("unknown: 路径失败",
                        trip(chen), data().failLeg("ORIGIN", "陈家祠"),
                        FindingLevel.UNKNOWN, "PATH_FAILED"))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r23Cases")
    void r23Branch(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = itemFinding(result.findings(), RuleCode.R2_3, 1);

        assertThat(finding.level()).isEqualTo(testCase.level());
        if (testCase.reason() != null) {
            assertThat(finding.evidence()).containsEntry("reason", testCase.reason());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r23Cases")
    void r23UnknownAndNaHaveNoPenalty(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = itemFinding(result.findings(), RuleCode.R2_3, 1);

        if (testCase.level() == FindingLevel.UNKNOWN || testCase.level() == FindingLevel.NA) {
            assertThat(finding.penalty()).isZero();
        }
    }

    // ------------------------------------------------------------ R2.4

    static Stream<Arguments> r24Cases() {
        return Stream.of(
                Arguments.of(new Case("NA: 空日",
                        trip().day(1, DATE, LocalTime.of(9, 0), List.of()).build(),
                        data(), FindingLevel.NA, "EMPTY_DAY")),

                Arguments.of(new Case("unknown: 缺 origin",
                        trip().origin(null).day(List.of(
                                item(1, "陈家祠", 113.0, 23.0).durationMin(60).build())).build(),
                        data(), FindingLevel.UNKNOWN, "MISSING_ORIGIN")),

                Arguments.of(new Case("unknown: 路径失败",
                        trip(item(1, "陈家祠", 113.0, 23.0).durationMin(60).build()),
                        data().failLeg("ORIGIN", "陈家祠"),
                        FindingLevel.UNKNOWN, "PATH_FAILED")),

                Arguments.of(new Case("fail: daySpan 超过 STANDARD 预算 540",
                        trip().day(1, DATE, LocalTime.of(9, 0), List.of(
                                item(1, "超长项目", 113.0, 23.0)
                                        .durationMin(541).bufferMin(0).build())).build(),
                        data().defaultCommute(0), FindingLevel.FAIL, null)),

                Arguments.of(new Case("pass: daySpan 恰等于预算（边界）",
                        trip().day(1, DATE, LocalTime.of(9, 0), List.of(
                                item(1, "项目", 113.0, 23.0)
                                        .durationMin(540).bufferMin(0).build())).build(),
                        data().defaultCommute(0), FindingLevel.PASS, null)),

                Arguments.of(new Case("fail: EASY 预算 420 超时",
                        trip().pace("EASY").day(1, DATE, LocalTime.of(9, 0), List.of(
                                item(1, "项目", 113.0, 23.0)
                                        .durationMin(421).bufferMin(0).build())).build(),
                        data().defaultCommute(0), FindingLevel.FAIL, null)),

                Arguments.of(new Case("pass: COMPACT 预算 660 内",
                        trip().pace("COMPACT").day(1, DATE, LocalTime.of(9, 0), List.of(
                                item(1, "项目", 113.0, 23.0)
                                        .durationMin(600).bufferMin(0).build())).build(),
                        data().defaultCommute(0), FindingLevel.PASS, null))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r24Cases")
    void r24Branch(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = dayFinding(result.findings(), RuleCode.R2_4);

        assertThat(finding.level()).isEqualTo(testCase.level());
        if (testCase.reason() != null) {
            assertThat(finding.evidence()).containsEntry("reason", testCase.reason());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("r24Cases")
    void r24UnknownAndNaHaveNoPenalty(Case testCase) {
        ValidationResult result = engine.validate(testCase.trip(), testCase.data());
        Finding finding = dayFinding(result.findings(), RuleCode.R2_4);

        if (testCase.level() == FindingLevel.UNKNOWN || testCase.level() == FindingLevel.NA) {
            assertThat(finding.penalty()).isZero();
        }
    }

    @ParameterizedTest
    @MethodSource("r24Explanation")
    void r24EvidenceCarriesDaySpanAndComponents(TripInput trip, ValidationFixtures.FakeData data) {
        ValidationResult result = engine.validate(trip, data);
        Finding finding = dayFinding(result.findings(), RuleCode.R2_4);

        assertThat(finding.evidence())
                .containsEntry("daySpan", 160)
                .containsEntry("paceBudget", 540)
                .containsEntry("commuteTotal", 20)
                .containsEntry("durationTotal", 120)
                .containsEntry("bufferTotal", 20)
                .containsEntry("idleMin", 0)
                .containsEntry("dayStart", "09:00")
                .containsEntry("lastEnd", "11:40");
    }

    static Stream<Arguments> r24Explanation() {
        return Stream.of(Arguments.of(
                trip().day(List.of(
                        item(1, "A", 113.0, 23.0).durationMin(60).build(),
                        item(2, "B", 113.1, 23.0).durationMin(60).build())).build(),
                data().defaultCommute(10)));
    }

    @ParameterizedTest(name = "missing origin also emits MISSING_ORIGIN")
    @MethodSource("missingOriginTrip")
    void missingOriginEmitsAuxiliaryWarning(TripInput trip, ValidationFixtures.FakeData data) {
        ValidationResult result = engine.validate(trip, data);

        assertThat(result.findingsOf(RuleCode.MISSING_ORIGIN)).hasSize(1);
        Finding warning = result.findingsOf(RuleCode.MISSING_ORIGIN).get(0);
        assertThat(warning.level()).isEqualTo(FindingLevel.WARN);
        assertThat(warning.penalty()).isZero();
    }

    static Stream<Arguments> missingOriginTrip() {
        return Stream.of(Arguments.of(
                trip().origin(null).day(List.of(
                        item(1, "A", 113.0, 23.0).build())).build(),
                data()));
    }

    @Test
    void r23FailCopyCarriesPoiAndPlannedTimes() {
        PlanItem chen = item(1, "陈家祠", 113.0, 23.0).durationMin(60).build();
        Finding overClose = itemFinding(
                engine.validate(trip(chen),
                        data().open("陈家祠", DATE,
                                new OpenSegment(LocalTime.of(9, 0), LocalTime.of(10, 0),
                                        LocalTime.of(9, 50)))).findings(),
                RuleCode.R2_3, 1);
        assertThat(overClose.level()).isEqualTo(FindingLevel.FAIL);
        assertThat(overClose.suggestion())
                .contains("「陈家祠」计划")
                .contains("09:20–10:20")
                .contains("未完整落在开放时段内");

        Finding closed = itemFinding(
                engine.validate(trip(chen), data().closed("陈家祠", DATE)).findings(),
                RuleCode.R2_3, 1);
        assertThat(closed.suggestion())
                .contains("「陈家祠」在 " + DATE + " 闭馆")
                .contains("调整到相邻日");
    }

    @Test
    void r24FailCopyCarriesDaySpanAndPaceBudget() {
        TripInput input = trip().day(1, DATE, LocalTime.of(9, 0), List.of(
                item(1, "超长项目", 113.0, 23.0).durationMin(541).bufferMin(0).build())).build();

        Finding finding = dayFinding(engine.validate(input, data().defaultCommute(0)).findings(),
                RuleCode.R2_4);

        assertThat(finding.level()).isEqualTo(FindingLevel.FAIL);
        assertThat(finding.suggestion())
                .contains("第 1 天预计跨度 541 分钟")
                .contains("超过「标准」预算 540 分钟")
                .contains("移出部分项目");
    }

    @Test
    void missingOriginSuggestionsAreActionable() {
        TripInput input = trip().origin(null).day(List.of(
                item(1, "陈家祠", 113.0, 23.0).durationMin(60).build())).build();
        ValidationResult result = engine.validate(input, data());

        assertThat(result.findingsOf(RuleCode.MISSING_ORIGIN).get(0).suggestion())
                .contains("未填写出发地").contains("补充出发地名称与坐标");
        assertThat(result.findingsOf(RuleCode.R2_4).get(0).suggestion())
                .contains("未填写出发地").contains("补充出发地名称与坐标");
    }

    private static Finding itemFinding(List<Finding> findings, RuleCode ruleCode, int orderNo) {
        return findings.stream()
                .filter(f -> f.ruleCode() == ruleCode)
                .filter(f -> f.itemRef() != null
                        && Integer.valueOf(orderNo).equals(f.itemRef().orderNo()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No " + ruleCode + " finding for orderNo " + orderNo));
    }

    private static Finding dayFinding(List<Finding> findings, RuleCode ruleCode) {
        return findings.stream()
                .filter(f -> f.ruleCode() == ruleCode)
                .filter(f -> f.itemRef() != null && Integer.valueOf(0).equals(f.itemRef().orderNo()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No day-level " + ruleCode + " finding"));
    }
}
