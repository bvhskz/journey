package com.journey.domain.validation.repair;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.enums.RuleCode;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ScoringPolicyTest {

    private final ScoringPolicy policy = new ScoringPolicy();

    private static Finding finding(RuleCode rule, FindingLevel level, Integer dayNo, int penalty) {
        ItemRef ref = dayNo == null ? null : new ItemRef(dayNo, 1);
        return new Finding(ref, rule, "1.0.0", level, Map.of(), null, penalty, false, null);
    }

    @Test
    void capsSameRuleSameDayAtTwoAndMarksThirdAsCapped() {
        List<Finding> findings = List.of(
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18),
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18),
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18));

        RepairMetrics metrics = policy.metrics(findings);
        assertThat(metrics.failCount()).isEqualTo(3);
        assertThat(metrics.weightedPenalty()).isEqualTo(54);
        assertThat(metrics.cappedPenalty()).isEqualTo(36);
        assertThat(metrics.score()).isEqualTo(64);

        List<Finding> capped = policy.applyCaps(findings);
        assertThat(capped).extracting(Finding::capped).containsExactly(false, false, true);
    }

    @Test
    void capsTripLevelRuleAtOne() {
        List<Finding> findings = List.of(
                finding(RuleCode.R4_1, FindingLevel.WARN, null, 3),
                finding(RuleCode.R4_1, FindingLevel.WARN, null, 3));
        RepairMetrics metrics = policy.metrics(findings);
        assertThat(metrics.failCount()).isZero();
        assertThat(metrics.weightedPenalty()).isEqualTo(6);
        assertThat(metrics.cappedPenalty()).isEqualTo(3);
        assertThat(metrics.score()).isEqualTo(97);
        assertThat(policy.applyCaps(findings)).extracting(Finding::capped)
                .containsExactly(false, true);
    }

    @Test
    void countsDayLevelRulesPerDay() {
        List<Finding> findings = List.of(
                finding(RuleCode.R4_2, FindingLevel.WARN, 1, 4),
                finding(RuleCode.R4_2, FindingLevel.WARN, 1, 4),
                finding(RuleCode.R4_2, FindingLevel.WARN, 2, 4),
                finding(RuleCode.R4_2, FindingLevel.WARN, 2, 4),
                finding(RuleCode.R4_2, FindingLevel.WARN, 2, 4));
        RepairMetrics metrics = policy.metrics(findings);
        assertThat(metrics.weightedPenalty()).isEqualTo(20);
        assertThat(metrics.cappedPenalty()).isEqualTo(16);
        assertThat(metrics.score()).isEqualTo(84);
        assertThat(policy.applyCaps(findings)).extracting(Finding::capped)
                .containsExactly(false, false, false, false, true);
    }

    @Test
    void ignoresPassUnknownAndNa() {
        List<Finding> findings = List.of(
                finding(RuleCode.R1_1, FindingLevel.PASS, 1, 18),
                finding(RuleCode.R1_1, FindingLevel.UNKNOWN, 1, 0),
                finding(RuleCode.R1_2, FindingLevel.NA, 1, 0),
                finding(RuleCode.R2_1, FindingLevel.WARN, 1, 4));
        RepairMetrics metrics = policy.metrics(findings);
        assertThat(metrics.failCount()).isZero();
        assertThat(metrics.weightedPenalty()).isEqualTo(4);
        assertThat(metrics.cappedPenalty()).isEqualTo(4);
        assertThat(metrics.score()).isEqualTo(96);
    }

    @Test
    void clampsScoreAtZero() {
        List<Finding> findings = new ArrayList<>();
        for (int day = 1; day <= 7; day++) {
            findings.add(finding(RuleCode.R1_1, FindingLevel.FAIL, day, 18));
            findings.add(finding(RuleCode.R1_1, FindingLevel.FAIL, day, 18));
            findings.add(finding(RuleCode.R1_1, FindingLevel.FAIL, day, 18));
            findings.add(finding(RuleCode.R2_2, FindingLevel.FAIL, day, 12));
            findings.add(finding(RuleCode.R2_2, FindingLevel.FAIL, day, 12));
        }
        RepairMetrics metrics = policy.metrics(findings);
        assertThat(metrics.score()).isZero();
        assertThat(metrics.cappedPenalty()).isEqualTo(36 * 7 + 24 * 7);
    }

    @Test
    void failCountCountsOnlyFailLevel() {
        List<Finding> findings = List.of(
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18),
                finding(RuleCode.R2_1, FindingLevel.WARN, 1, 4),
                finding(RuleCode.R1_2, FindingLevel.FAIL, 1, 5));
        assertThat(policy.metrics(findings).failCount()).isEqualTo(2);
    }

    @Test
    void emptyFindingsIsFullScore() {
        RepairMetrics metrics = policy.metrics(List.of());
        assertThat(metrics).isEqualTo(new RepairMetrics(0, 0, 0, 100));
        assertThat(policy.applyCaps(List.of())).isEmpty();
    }

    @Test
    void unknownAndNaNeverDeductEvenWithNonZeroPenalty() {
        List<Finding> findings = List.of(
                finding(RuleCode.R1_1, FindingLevel.UNKNOWN, 1, 99),
                finding(RuleCode.R2_2, FindingLevel.NA, 1, 99),
                finding(RuleCode.R2_3, FindingLevel.PASS, 1, 99));
        RepairMetrics metrics = policy.metrics(findings);
        assertThat(metrics.failCount()).isZero();
        assertThat(metrics.weightedPenalty()).isZero();
        assertThat(metrics.cappedPenalty()).isZero();
        assertThat(metrics.score()).isEqualTo(100);
        assertThat(policy.applyCaps(findings)).allMatch(f -> !f.capped());
    }

    @Test
    void capsAreCountedPerRuleAndResetPerDay() {
        List<Finding> findings = List.of(
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18),
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18),
                finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18),
                finding(RuleCode.R1_2, FindingLevel.WARN, 1, 5),
                finding(RuleCode.R1_2, FindingLevel.WARN, 1, 5),
                finding(RuleCode.R1_2, FindingLevel.WARN, 1, 5),
                finding(RuleCode.R1_1, FindingLevel.FAIL, 2, 18));
        RepairMetrics metrics = policy.metrics(findings);
        // day1: R1.1 18*2 + R1.2 5*2；day2: R1.1 18
        assertThat(metrics.cappedPenalty()).isEqualTo(36 + 10 + 18);
        assertThat(metrics.weightedPenalty()).isEqualTo(54 + 15 + 18);
        assertThat(metrics.score()).isEqualTo(36);
        assertThat(policy.applyCaps(findings)).extracting(Finding::capped)
                .containsExactly(false, false, true, false, false, true, false);
    }

    @Test
    void metricsIgnoreIncomingCappedFlagsAndApplyCapsIsIdempotent() {
        List<Finding> alreadyCapped = List.of(
                new Finding(new ItemRef(1, 1), RuleCode.R1_1, "1.0.0", FindingLevel.FAIL,
                        Map.of(), null, 18, true, null),
                new Finding(new ItemRef(1, 2), RuleCode.R1_1, "1.0.0", FindingLevel.FAIL,
                        Map.of(), null, 18, true, null));
        assertThat(policy.metrics(alreadyCapped).cappedPenalty()).isEqualTo(36);
        List<Finding> once = policy.applyCaps(alreadyCapped);
        assertThat(once).extracting(Finding::capped).containsExactly(false, false);
        assertThat(policy.applyCaps(once)).isEqualTo(once);
    }

    @Test
    void scoreBoundaryValues() {
        // 1 分扣分 → 99；恰好 100 分扣分 → 0；超过 100 仍 clamp 到 0
        List<Finding> one = List.of(finding(RuleCode.R2_1, FindingLevel.WARN, 1, 1));
        assertThat(policy.metrics(one).score()).isEqualTo(99);

        List<Finding> hundred = new ArrayList<>();
        // dayRules: 每个 (rule, day) 最多 2 条；用 6 个规则凑满 100
        hundred.add(finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18));
        hundred.add(finding(RuleCode.R1_1, FindingLevel.FAIL, 1, 18));
        hundred.add(finding(RuleCode.R1_1, FindingLevel.FAIL, 2, 18));
        hundred.add(finding(RuleCode.R1_1, FindingLevel.FAIL, 2, 18));
        hundred.add(finding(RuleCode.R1_1, FindingLevel.FAIL, 3, 18));
        hundred.add(finding(RuleCode.R1_1, FindingLevel.FAIL, 3, 18));
        hundred.add(finding(RuleCode.R2_2, FindingLevel.FAIL, 1, 12));
        hundred.add(finding(RuleCode.R2_2, FindingLevel.FAIL, 2, 12));
        hundred.add(finding(RuleCode.R2_2, FindingLevel.FAIL, 3, 12));
        hundred.add(finding(RuleCode.R2_2, FindingLevel.FAIL, 4, 12));
        hundred.add(finding(RuleCode.R2_2, FindingLevel.FAIL, 5, 12));
        hundred.add(finding(RuleCode.R2_2, FindingLevel.FAIL, 6, 12));
        // 18*6=108, 12*6=72 → 180 → clamp 0
        assertThat(policy.metrics(hundred).score()).isZero();
    }
}
