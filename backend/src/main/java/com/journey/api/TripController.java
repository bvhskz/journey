package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDto;
import com.journey.application.TripAppService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行程接口，对应契约 {@code docs/openapi.yaml}。
 *
 * <ul>
 *   <li>POST /api/trips —— 成功 201 + TripDto；参数错误 40001；业务约束 42201</li>
 *   <li>GET  /api/trips/{id} —— 成功 200 + TripDto；不存在 40401</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/trips")
public class TripController {

    private final TripAppService tripAppService;

    public TripController(TripAppService tripAppService) {
        this.tripAppService = tripAppService;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<TripDto>> create(@Valid @RequestBody TripCreateReq req) {
        TripDto body = tripAppService.create(req);
        // 契约要求 201；统一响应体的 status 仍为 0（成功）
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(body));
    }

    @GetMapping("/{id}")
    public ApiResponse<TripDto> get(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @RequestParam(defaultValue = "true") boolean includeItems) {
        return ApiResponse.ok(tripAppService.get(id, includeItems));
    }
}