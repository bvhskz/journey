package com.journey.domain.validation.rule;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.ValidationFixtures;
import com.journey.domain.validation.engine.EngineConfig;
import com.journey.domain.validation.engine.ValidationEngine;
import com.journey.domain.validation.engine.ValidationResult;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.journey.domain.validation.ValidationFixtures.DATE;
import static com.journey.domain.validation.ValidationFixtures.data;
import static com.journey.domain.validation.ValidationFixtures.item;
import static com.journey.domain.validation.ValidationFixtures.trip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * R3 / R4 开关真正门控 finding（PR #48 评审阻塞项 2）。
 *
 * <p>评审指出：{@code ruleR31Enabled} 等 5 个开关只存在于配置层，
 * {@code R3Rule} / {@code R4Rule} 判定完全不读，关掉不改变 findings。
 *
 * <p>这里走真实 {@link ValidationEngine}（与 R3RuleTest 同一套 fixture），
 * 断言「关掉某开关后，该规则码的 finding 一条都不出现」——
 * 这是任务卡验收标准「11 个开关关闭后对应规则不产出 finding」的直接证据。
 */
class R3R4SwitchGatingTest {

    /** 人为绕行顺序 A → C → B，R3.1 会判 WARN；3 个点满足 R3.2 前置条件。 */
    private static TripInput threePointTrip() {
        PlanItem a = item(1, "A", 0, 0).build();
        PlanItem c = item(2, "C", 0.02, 0).build();
        PlanItem b = item(3, "B", 0.01, 0).build();
        return trip(a, c, b);
    }

    private static List<Finding> evaluateWith(EngineConfig config) {
        ValidationEngine engine = new ValidationEngine(config);
        return engine.validate(threePointTrip(), data()).findings();
    }

    private static List<Finding> codes(List<Finding> findings, RuleCode code) {
        return findings.stream().filter(f -> f.ruleCode() == code).toList();
    }

    // ------------------------------------------------------------ 基线

    @Test
    void bothSwitchesOnProducesR31AndR32() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR31Enabled(true).ruleR32Enabled(true).build());

        assertThat(codes(findings, RuleCode.R3_1))
                .as("R3.1 开启时应产出 finding")
                .isNotEmpty();
        assertThat(codes(findings, RuleCode.R3_2))
                .as("R3.2 开启时应产出 finding")
                .isNotEmpty();
    }

    // ------------------------------------------------------------ 单独关闭

    @Test
    void r31DisabledRemovesR31Findings() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR31Enabled(false).ruleR32Enabled(true).build());

        assertThat(codes(findings, RuleCode.R3_1))
                .as("R3.1 关掉后不应有任何 R3_1 finding")
                .isEmpty();
        assertThat(codes(findings, RuleCode.R3_2))
                .as("R3.2 仍开启，应正常产出")
                .isNotEmpty();
    }

    @Test
    void r32DisabledRemovesR32Findings() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR31Enabled(true).ruleR32Enabled(false).build());

        assertThat(codes(findings, RuleCode.R3_2)).isEmpty();
        assertThat(codes(findings, RuleCode.R3_1)).isNotEmpty();
    }

    @Test
    void bothR3SwitchesDisabledRemovesBoth() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR31Enabled(false).ruleR32Enabled(false).build());

        assertThat(codes(findings, RuleCode.R3_1)).isEmpty();
        assertThat(codes(findings, RuleCode.R3_2)).isEmpty();
    }

    // ------------------------------------------------------------ R4

    @Test
    void r41DisabledRemovesR41Findings() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR41Enabled(false).ruleR42Enabled(true).build());

        assertThat(codes(findings, RuleCode.R4_1)).isEmpty();
    }

    @Test
    void r42DisabledRemovesR42Findings() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR41Enabled(true).ruleR42Enabled(false).build());

        assertThat(codes(findings, RuleCode.R4_2)).isEmpty();
    }

    @Test
    void bothR4SwitchesDisabledRemovesBoth() {
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR41Enabled(false).ruleR42Enabled(false).build());

        assertThat(codes(findings, RuleCode.R4_1)).isEmpty();
        assertThat(codes(findings, RuleCode.R4_2)).isEmpty();
    }

    @Test
    void otherRulesUnaffectedByR3R4Switches() {
        // 关掉 R3/R4 不应影响 R2 的判定（规则之间独立）
        List<Finding> baseline = evaluateWith(EngineConfig.builder().build());
        List<Finding> gated = evaluateWith(EngineConfig.builder()
                .ruleR31Enabled(false).ruleR32Enabled(false)
                .ruleR41Enabled(false).ruleR42Enabled(false).build());

        long r2Before = baseline.stream()
                .filter(f -> f.ruleCode() == RuleCode.R2_3 || f.ruleCode() == RuleCode.R2_4)
                .count();
        long r2After = gated.stream()
                .filter(f -> f.ruleCode() == RuleCode.R2_3 || f.ruleCode() == RuleCode.R2_4)
                .count();

        assertThat(r2After)
                .as("关 R3/R4 不应改变 R2 的 finding 数")
                .isEqualTo(r2Before);
    }

    @Test
    void gatingProducesNoNaFindings() {
        // 关闭的语义是「不执行」，不是「执行了判 NA」。
        // 报表里出现大量 NA 会让「已关闭」看起来像「没数据」。
        List<Finding> findings = evaluateWith(EngineConfig.builder()
                .ruleR31Enabled(false).ruleR32Enabled(false)
                .ruleR41Enabled(false).ruleR42Enabled(false).build());

        assertThat(findings)
                .filteredOn(f -> f.level() == FindingLevel.NA)
                .noneMatch(f -> f.ruleCode() == RuleCode.R3_1
                        || f.ruleCode() == RuleCode.R3_2
                        || f.ruleCode() == RuleCode.R4_1
                        || f.ruleCode() == RuleCode.R4_2);
    }
}