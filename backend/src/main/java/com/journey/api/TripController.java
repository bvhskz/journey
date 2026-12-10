package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.TripCreateReq;
import com.journey.api.dto.TripDto;
import com.journey.api.dto.TripItemsUpdateReq;
import com.journey.application.TripAppService;
import com.journey.application.TripItemAppService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行程接口，对应契约 {@code docs/openapi.yaml} v2。
 *
 * <ul>
 *   <li>POST /api/trips —— 201 + TripDto；40001 / 42201</li>
 *   <li>GET  /api/trips/{id} —— 200 + TripDto；40401</li>
 *   <li>PUT  /api/trips/{id}/items —— 200 + TripDto；40401 / 40901（有运行中任务）/ 42201</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/trips")
public class TripController {

    private final TripAppService tripAppService;
    private final TripItemAppService tripItemAppService;

    public TripController(TripAppService tripAppService, TripItemAppService tripItemAppService) {
        this.tripAppService = tripAppService;
        this.tripItemAppService = tripItemAppService;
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

    /**
     * 覆盖式保存行程项；{@code lock=true} 时 DRAFT → READY。
     */
    @PutMapping("/{id}/items")
    public ApiResponse<TripDto> updateItems(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @Valid @RequestBody TripItemsUpdateReq req) {
        return ApiResponse.ok(tripItemAppService.updateItems(id, req));
    }
}