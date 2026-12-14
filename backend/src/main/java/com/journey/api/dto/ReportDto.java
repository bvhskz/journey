package com.journey.api.dto;

import com.journey.domain.enums.RunStatus;

import java.util.List;
import java.util.Map;

/**
 * 校验报告投影，对应契约 {@code Report}。
 *
 * <p>报告只读本次运行的快照，不 join 当前行程与知识库。阶段二报告雏形
 * 只有 findings 与输入快照，{@code score} / {@code status} 可为空。
 */
public record ReportDto(
        Long runId,
        Long tripId,
        String rulesetVersion,
        String configHash,
        Integer score,
        RunStatus status,
        Integer iterations,
        List<FindingDto> findings,
        List<RepairTraceDto> repairTrace,
        Map<String, Object> inputSnapshot,
        Map<String, Object> reportSnapshot,
        Map<String, Object> datasourceVersions
) {
}
