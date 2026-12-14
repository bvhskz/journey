package com.journey.domain.validation.repair;

import com.journey.domain.enums.FindingLevel;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.ItemRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 评分策略：扣分封顶、未封顶惩罚和与可行性评分。
 *
 * <p>口径：
 * <ul>
 *   <li>仅 WARN / FAIL 计分；UNKNOWN / N-A / PASS 不扣分；</li>
 *   <li>同一 (ruleCode, dayNo) 最多计 2 条；trip 级（itemRef 为 null，如 R4.1）最多计 1 条；</li>
 *   <li>第 cap+1 条起只展示不扣分，{@link #applyCaps} 将其 {@code capped} 置 true；</li>
 *   <li>{@code weightedPenalty} = Σ WARN/FAIL 原始扣分（不封顶），仅供修正字典序比较；</li>
 *   <li>{@code score = clamp(100 − ΣcappedPenalty, 0, 100)}，结果为整数。</li>
 * </ul>
 */
public final class ScoringPolicy {

    public static final int SCORE_BASE = 100;
    public static final int CAP_PER_DAY = 2;
    public static final int CAP_TRIP = 1;

    public RepairMetrics metrics(List<Finding> findings) {
        List<Finding> list = findings == null ? List.of() : findings;
        int failCount = 0;
        int weightedPenalty = 0;
        int cappedPenalty = 0;
        Map<String, Integer> counts = new HashMap<>();
        for (Finding finding : list) {
            if (finding == null || !counted(finding.level())) {
                continue;
            }
            weightedPenalty += finding.penalty();
            if (finding.level() == FindingLevel.FAIL) {
                failCount++;
            }
            String key = capKey(finding);
            int count = counts.merge(key, 1, Integer::sum);
            if (count <= capOf(finding)) {
                cappedPenalty += finding.penalty();
            }
        }
        int score = Math.max(0, Math.min(SCORE_BASE, SCORE_BASE - cappedPenalty));
        return new RepairMetrics(failCount, weightedPenalty, cappedPenalty, score);
    }

    public int failCount(List<Finding> findings) {
        return metrics(findings).failCount();
    }

    public int weightedPenalty(List<Finding> findings) {
        return metrics(findings).weightedPenalty();
    }

    public int cappedPenalty(List<Finding> findings) {
        return metrics(findings).cappedPenalty();
    }

    public int score(List<Finding> findings) {
        return metrics(findings).score();
    }

    /**
     * 按评分口径写回 capped 标记：超出同一 (规则, 天) / trip 级封顶的 finding
     * 标记 {@code capped=true}（仅展示不扣分），其余归一为 false。
     */
    public List<Finding> applyCaps(List<Finding> findings) {
        if (findings == null || findings.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> counts = new HashMap<>();
        List<Finding> result = new ArrayList<>(findings.size());
        for (Finding finding : findings) {
            if (finding == null) {
                continue;
            }
            boolean capped = false;
            if (counted(finding.level())) {
                int count = counts.merge(capKey(finding), 1, Integer::sum);
                capped = count > capOf(finding);
            }
            result.add(new Finding(
                    finding.itemRef(),
                    finding.ruleCode(),
                    finding.ruleVersion(),
                    finding.level(),
                    finding.evidence(),
                    finding.suggestion(),
                    finding.penalty(),
                    capped,
                    finding.durationSource()));
        }
        return List.copyOf(result);
    }

    public static boolean counted(FindingLevel level) {
        return level == FindingLevel.WARN || level == FindingLevel.FAIL;
    }

    /** 封顶键：trip 级（itemRef 为 null）按规则；其余按 (规则, 天)。 */
    static String capKey(Finding finding) {
        ItemRef ref = finding.itemRef();
        String rule = finding.ruleCode() == null ? "" : finding.ruleCode().name();
        if (ref == null) {
            return rule + "|TRIP";
        }
        return rule + "|D" + ref.dayNo();
    }

    static int capOf(Finding finding) {
        return finding.itemRef() == null ? CAP_TRIP : CAP_PER_DAY;
    }
}
