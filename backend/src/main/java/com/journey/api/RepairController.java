package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.RepairSubmitReq;
import com.journey.application.RepairJobService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 修正任务接口，对应契约 v4.0.0。
 *
 * <ul>
 *   <li>POST /api/trips/{id}/repair —— 202 + {jobId}；40001 / 40401 / 40901 / 42201 / 42901</li>
 * </ul>
 *
 * <p>提交后用现有 {@code GET /api/validation-jobs/{jobId}} 轮询，
 * 任务完成后 {@code runId} 指向<b>新建的修正运行</b>（源 run 保留不变）。
 *
 * <p>写接口的 {@code X-Invite-Code} 由现有过滤器统一校验，本类不重复处理。
 */
@RestController
@RequestMapping("/api")
public class RepairController {

    private final RepairJobService repairJobService;

    public RepairController(RepairJobService repairJobService) {
        this.repairJobService = repairJobService;
    }

    @PostMapping("/trips/{id}/repair")
    public ResponseEntity<ApiResponse<JobAcceptedDto>> submit(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @Valid @RequestBody RepairSubmitReq req) {
        JobAcceptedDto body = repairJobService.submit(id, req.runId());
        // 契约要求 202
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(body));
    }
}