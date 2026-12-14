package com.journey.domain.validation.repair;

/**
 * 修正过程指标：fail 数、未封顶惩罚和、封顶扣分与可行性评分。
 *
 * <p>字典序接受比较使用 {@code (failCount, weightedPenalty, -score)}；
 * {@code weightedPenalty} 只参与比较，不写入评分。
 */
public record RepairMetrics(
        int failCount,
        int weightedPenalty,
        int cappedPenalty,
        int score
) {
}
