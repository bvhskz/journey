package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.JobAcceptedDto;
import com.journey.api.dto.JobStatusDto;
import com.journey.api.dto.ValidationSubmitReq;
import com.journey.application.ValidationJobService;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 校验任务接口，对应契约 {@code docs/openapi.yaml} v2。
 *
 * <ul>
 *   <li>POST /api/trips/{id}/validate —— 202 + {jobId}；40401 / 40901 / 42201</li>
 *   <li>GET  /api/validation-jobs/{jobId} —— 200 + JobStatus；40401</li>
 * </ul>
 *
 * <p>请求体可省略，省略等价于 {@code force=false}。
 */
@RestController
@RequestMapping("/api")
public class ValidationJobController {

    private final ValidationJobService validationJobService;

    public ValidationJobController(ValidationJobService validationJobService) {
        this.validationJobService = validationJobService;
    }

    @PostMapping("/trips/{id}/validate")
    public ResponseEntity<ApiResponse<JobAcceptedDto>> submit(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @RequestBody(required = false) ValidationSubmitReq req) {
        // 契约：请求体可省略，省略或 force 为 null 均等价于 force=false
        Boolean force = (req == null || req.force() == null) ? Boolean.FALSE : req.force();
        JobAcceptedDto body = validationJobService.submit(id, force);
        // 契约要求 202
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.ok(body));
    }

    @GetMapping("/validation-jobs/{jobId}")
    public ApiResponse<JobStatusDto> getJob(
            @PathVariable @Min(value = 1, message = "任务 ID 必须为正整数") Long jobId) {
        return ApiResponse.ok(validationJobService.getJob(jobId));
    }
}