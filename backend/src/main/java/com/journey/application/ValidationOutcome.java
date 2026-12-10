package com.journey.application;

import com.journey.api.dto.FindingDto;

import java.util.List;
import java.util.Map;

/**
 * 一次校验的完整产物，由 {@code ValidationJobRunner.finish} 一次性落库。
 *
 * <p>2.7 起编排器不只返回 findings，还要给出 {@code report_snapshot}（供 C 的 2.8 只读消费）
 * 与 {@code datasource_versions}（数据来源版本，不得含密钥）。
 *
 * @param findings           契约发现列表
 * @param reportSnapshot     报告快照，结构见 {@code RuleSetOrchestrator#buildReportSnapshot}
 * @param datasourceVersions 数据源版本，如 {@code {"amap":"fixture-2.6","knowledge":"...","configHash":"..."}}
 */
public record ValidationOutcome(
        List<FindingDto> findings,
        Map<String, Object> reportSnapshot,
        Map<String, Object> datasourceVersions
) {

    public ValidationOutcome {
        findings = findings == null ? List.of() : List.copyOf(findings);
        reportSnapshot = reportSnapshot == null ? Map.of() : Map.copyOf(reportSnapshot);
        datasourceVersions = datasourceVersions == null ? Map.of() : Map.copyOf(datasourceVersions);
    }
}