package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.PreferencesOverrideDto;
import com.journey.api.dto.TripDto;
import com.journey.application.TripAppService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 写回行程偏好（契约 v3.2 {@code PUT /api/trips/{id}/preferences}）。
 *
 * <p>仅 DRAFT 可更新；运行中任务或非 DRAFT 返回 40901，行程不存在 40401，
 * 预算/标签业务约束 42201。只更新请求中给出的字段。
 */
@RestController
@RequestMapping("/api/trips")
public class TripPreferencesController {

    private final TripAppService tripAppService;

    public TripPreferencesController(TripAppService tripAppService) {
        this.tripAppService = tripAppService;
    }

    @PutMapping("/{id}/preferences")
    public ApiResponse<TripDto> updatePreferences(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @Valid @RequestBody PreferencesOverrideDto req) {
        return ApiResponse.ok(tripAppService.updatePreferences(id, req));
    }
}
