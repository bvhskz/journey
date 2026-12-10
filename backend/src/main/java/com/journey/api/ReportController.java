package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.ReportDto;
import com.journey.application.ReportAppService;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 报告接口，对应契约 {@code docs/openapi.yaml} v2。
 *
 * <p>只读最近一次（或指定 {@code runId}）的运行快照，不重算；不存在时 40401。
 */
@RestController
@RequestMapping("/api/trips")
public class ReportController {

    private final ReportAppService reportAppService;

    public ReportController(ReportAppService reportAppService) {
        this.reportAppService = reportAppService;
    }

    @GetMapping("/{id}/report")
    public ApiResponse<ReportDto> getReport(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @RequestParam(required = false) @Min(value = 1, message = "运行 ID 必须为正整数") Long runId) {
        return ApiResponse.ok(reportAppService.getReport(id, runId));
    }
}