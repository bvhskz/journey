package com.journey.domain.validation.engine;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.List;

import static com.journey.domain.validation.ValidationFixtures.DATE;
import static com.journey.domain.validation.ValidationFixtures.DAY_START;
import static com.journey.domain.validation.ValidationFixtures.data;
import static com.journey.domain.validation.ValidationFixtures.item;
import static com.journey.domain.validation.ValidationFixtures.trip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 六条本地规则整体输出、顺序稳定性与 unknown / N-A 口径。
 */
class ValidationEngineTest {

    private final ValidationEngine engine = new ValidationEngine();

    @Test
    void allSixLocalRulesProduceFindings() {
        TripInput trip = trip().tags("博物馆")
                .day(List.of(
                        item(1, "A", 0, 0).build(),
                        item(2, "B", 0.01, 0).build(),
                        item(3, "C", 0.02, 0).build()))
                .build();
        ValidationFixtures.FakeData data = data()
                .tags("A", "博物馆").tags("B", "博物馆").tags("C", "博物馆");

        ValidationResult result = engine.validate(trip, data);

        for (RuleCode ruleCode : List.of(RuleCode.R2_3, RuleCode.R2_4,
                RuleCode.R3_1, RuleCode.R3_2, RuleCode.R4_1, RuleCode.R4_2)) {
            assertThat(result.findingsOf(ruleCode))
                    .as("rule " + ruleCode + " should produce at least one finding")
                    .isNotEmpty();
        }
    }

    @Test
    void sameInputProducesIdenticalFindings() {
        TripInput trip = trip().tags("博物馆", "园林")
                .day(1, DATE, DAY_START, List.of(
                        item(1, "A", 0, 0).tags("博物馆").build(),
                        item(2, "B", 0.01, 0).build(),
                        item(3, "C", 0.02, 0).build()))
                .day(2, DATE.plusDays(1), DAY_START, List.of(
                        item(1, "D", 0.1, 0).build(),
                        item(2, "E", 0.11, 0).build(),
                        item(3, "F", 0.12, 0).build()))
                .build();
        ValidationFixtures.FakeData data = data().tags("A", "博物馆");

        ValidationResult first = engine.validate(trip, data);
        ValidationResult second = engine.validate(trip, data);

        assertThat(first.findings()).isEqualTo(second.findings());
    }

    @Test
    void unknownAndNaFindingsNeverCarryPenalty() {
        TripInput trip = trip().origin(null)
                .day(1, DATE, DAY_START, List.of())
                .day(2, DATE.plusDays(1), LocalTime.of(9, 0), List.of(
                        item(1, "A", 0, 0).build()))
                .build();
        ValidationFixtures.FakeData data = data().noOpenData("A");

        ValidationResult result = engine.validate(trip, data);

        boolean sawUnknown = false;
        boolean sawNa = false;
        for (Finding finding : result.findings()) {
            if (finding.level() == FindingLevel.UNKNOWN) {
                sawUnknown = true;
                assertThat(finding.penalty()).isZero();
            }
            if (finding.level() == FindingLevel.NA) {
                sawNa = true;
                assertThat(finding.penalty()).isZero();
            }
            assertThat(finding.capped()).isFalse();
        }
        assertThat(sawUnknown).isTrue();
        assertThat(sawNa).isTrue();
    }

    @Test
    void capturesFourDemoViolationTypes() {
        TripInput trip = trip()
                .day(1, DATE, DAY_START, List.of(
                        item(1, "陈家祠", 0, 0).durationMin(600).bufferMin(0).build()))
                .day(2, DATE.plusDays(1), DAY_START, List.of(
                        item(1, "陈家祠", 0, 0).durationMin(60).build(),
                        item(2, "广州塔", 0.03, 0).durationMin(60).build(),
                        item(3, "陈家祠", 0.02, 0).durationMin(60).build()))
                .build();
        ValidationFixtures.FakeData data = data()
                .defaultCommute(0)
                .closed("陈家祠", DATE);

        ValidationResult result = engine.validate(trip, data);

        // 闭馆 + 超 lastEntry 类：闭馆日直接 fail
        assertThat(result.findingsOf(RuleCode.R2_3))
                .anySatisfy(f -> assertThat(f.level()).isEqualTo(FindingLevel.FAIL));
        // daySpan 超预算
        assertThat(result.findingsOf(RuleCode.R2_4))
                .anySatisfy(f -> assertThat(f.level()).isEqualTo(FindingLevel.FAIL));
        // 绕行 > 1.20
        assertThat(result.findingsOf(RuleCode.R3_1))
                .anySatisfy(f -> assertThat(f.level()).isEqualTo(FindingLevel.WARN));
        // A→B→A 折返
        assertThat(result.findingsOf(RuleCode.R3_2))
                .anySatisfy(f -> assertThat(f.level()).isEqualTo(FindingLevel.WARN));
    }

    @Test
    void findingsUseConfiguredRuleVersion() {
        TripInput trip = trip(item(1, "A", 0, 0).build());

        ValidationResult result = engine.validate(trip, data());

        assertThat(result.findings())
                .isNotEmpty()
                .allSatisfy(finding ->
                        assertThat(finding.ruleVersion()).isEqualTo(engine.config().ruleVersion()));
    }
}
