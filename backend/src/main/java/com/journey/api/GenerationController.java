package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.dto.GenerateReq;
import com.journey.api.dto.GenerateRespDto;
import com.journey.api.dto.ImportReq;
import com.journey.api.dto.PreferencesParseReq;
import com.journey.api.dto.PreferencesParseResultDto;
import com.journey.api.dto.TripDto;
import com.journey.application.PreferenceParseService;
import com.journey.application.TripGenerateService;
import com.journey.application.TripImportService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 生成链路接口，对应契约 v3（阶段三 3.4）。
 *
 * <ul>
 *   <li>POST /api/trips/{id}/preferences/parse —— 200 + PreferencesParseResult</li>
 *   <li>POST /api/trips/{id}/generate —— 200 + GenerateResp</li>
 *   <li>POST /api/trips/{id}/import —— 200 + TripDto</li>
 * </ul>
 *
 * <p><b>三端点均为同步接口</b>，不创建 validation_job、不写 validation_run。
 *
 * <p><b>降级契约</b>：LLM 不可用 / 超时 / 输出不合法一律 200 + {@code degraded=true}，
 * <b>不用 5xx 代替 degraded</b>。
 */
@RestController
@RequestMapping("/api/trips")
public class GenerationController {

    private final PreferenceParseService parseService;
    private final TripGenerateService generateService;
    private final TripImportService importService;

    public GenerationController(PreferenceParseService parseService,
                                TripGenerateService generateService,
                                TripImportService importService) {
        this.parseService = parseService;
        this.generateService = generateService;
        this.importService = importService;
    }

    /** 自然语言偏好解析。LLM 不可用时返回 degraded=true 的空结果。 */
    @PostMapping("/{id}/preferences/parse")
    public ApiResponse<PreferencesParseResultDto> parsePreferences(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @Valid @RequestBody PreferencesParseReq req) {
        return ApiResponse.ok(parseService.parse(id, req.text()));
    }

    /** 生成候选行程。请求体可省略，省略时全部沿用行程默认偏好。 */
    @PostMapping("/{id}/generate")
    public ApiResponse<GenerateRespDto> generate(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @RequestBody(required = false) @Valid GenerateReq req) {
        return ApiResponse.ok(generateService.generate(id, req));
    }

    /** 粘贴导入。解析失败返回 42201，message 含「第 N 行：无法识别字段 X」。 */
    @PostMapping("/{id}/import")
    public ApiResponse<TripDto> importText(
            @PathVariable @Min(value = 1, message = "行程 ID 必须为正整数") Long id,
            @Valid @RequestBody ImportReq req) {
        return ApiResponse.ok(importService.importText(id, req.text()));
    }
}