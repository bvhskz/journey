package com.journey.domain.validation.rule;

import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R2.3 / R2.4 开关真正门控 finding（规划 2026-12-16 口径：R1.1–R4.2 共 10 条规则都必须可关）。
 */
class R2SwitchGatingTest {

    private static TripInput trip() {
        PlanItem chen = ValidationFixtures.item(1, "陈家祠", 113.0, 23.0)
                .durationMin(60).build();
        return ValidationFixtures.trip(chen);
    }

    private static List<Finding> evaluate(EngineConfig config) {
        return new ValidationEngine(config)
                .validate(trip(), ValidationFixtures.data())
                .findings();
    }

    private static boolean has(List<Finding> findings, RuleCode code) {
        return findings.stream().anyMatch(f -> f.ruleCode() == code);
    }

    @Test
    void defaultOnProducesR23AndR24() {
        List<Finding> findings = evaluate(EngineConfig.defaults());
        assertThat(has(findings, RuleCode.R2_3)).as("默认 R2.3 开启应产出 finding").isTrue();
        assertThat(has(findings, RuleCode.R2_4)).as("默认 R2.4 开启应产出 finding").isTrue();
    }

    @Test
    void r23DisabledRemovesOnlyR23() {
        List<Finding> findings = evaluate(EngineConfig.builder().ruleR23Enabled(false).build());
        assertThat(has(findings, RuleCode.R2_3)).as("R2.3 关闭后不得产出 R2.3 finding").isFalse();
        assertThat(has(findings, RuleCode.R2_4)).as("R2.4 仍开启应正常产出").isTrue();
    }

    @Test
    void r24DisabledRemovesOnlyR24() {
        List<Finding> findings = evaluate(EngineConfig.builder().ruleR24Enabled(false).build());
        assertThat(has(findings, RuleCode.R2_4)).isFalse();
        assertThat(has(findings, RuleCode.R2_3)).isTrue();
    }

    @Test
    void bothDisabledRemovesBoth() {
        List<Finding> findings = evaluate(EngineConfig.builder()
                .ruleR23Enabled(false).ruleR24Enabled(false).build());
        assertThat(has(findings, RuleCode.R2_3)).isFalse();
        assertThat(has(findings, RuleCode.R2_4)).isFalse();
    }
}
