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
}
