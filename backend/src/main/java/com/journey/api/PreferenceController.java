package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.PreferencesParseReq;
import com.journey.api.dto.PreferencesParseResultDto;
import com.journey.application.PreferenceParseService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 无 tripId 的偏好解析端点（契约 v3.1）。
 *
 * <p>{@code POST /api/preferences/parse}：解析本身不依赖行程数据，不校验行程存在，
 * 因此不返回 40401；请求/响应与旧 trip 级端点一致。旧的
 * {@code POST /api/trips/{id}/preferences/parse} 保留兼容。
 */
@RestController
@RequestMapping("/api/preferences")
public class PreferenceController {

    private final PreferenceParseService parseService;

    public PreferenceController(PreferenceParseService parseService) {
        this.parseService = parseService;
    }

    @PostMapping("/parse")
    public ApiResponse<PreferencesParseResultDto> parse(
            @Valid @RequestBody PreferencesParseReq req) {
        return ApiResponse.ok(parseService.parse(req.text()));
    }
}
