package com.journey.domain.validation.repair;

import com.journey.domain.enums.RunStatus;
import com.journey.domain.validation.model.Finding;
import com.journey.domain.validation.model.TripInput;

import java.util.List;

/**
 * 修正引擎一次运行的结果，供应用层落库新 run 与修正轨迹。
 *
 * @param finalTrip       修正后的行程状态（新建 run 的 inputSnapshot 来源）
 * @param finalFindings   修正后的 findings（capped 标记已按评分口径写回）
 * @param trace           修正轨迹（按轮次升序，含未接受的回滚与建议条目）
 * @param status          CONVERGED / NOT_CONVERGED
 * @param stopReason      停止原因：failCount=0 / REPEATED_STATE / MAX_ITERATIONS / NO_ACTION
 * @param iterations      实际执行的迭代轮数（0–3）
 * @param baselineMetrics 基线指标
 * @param finalMetrics    最终指标
 */
public record RepairOutcome(
        TripInput finalTrip,
        List<Finding> finalFindings,
        List<RepairTrace> trace,
        RunStatus status,
        String stopReason,
        int iterations,
        RepairMetrics baselineMetrics,
        RepairMetrics finalMetrics
) {

    public RepairOutcome {
        finalFindings = finalFindings == null ? List.of() : List.copyOf(finalFindings);
        trace = trace == null ? List.of() : List.copyOf(trace);
    }

    public boolean converged() {
        return status == RunStatus.CONVERGED;
    }
}
