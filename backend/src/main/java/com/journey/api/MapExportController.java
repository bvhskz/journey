package com.journey.api;

import com.journey.api.common.ApiResponse;
import com.journey.api.common.TraceIdContext;
import com.journey.api.dto.PoiSearchResponse;
import com.journey.application.ExportService;
import com.journey.application.PoiSearchAppService;
import com.journey.application.StaticMapService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * 地图 / 导出 / 检索端点（阶段五 5.3，契约 v5.0.0）。
 *
 * <h2>三个端点</h2>
 * <ul>
 *   <li>{@code GET /api/trips/{id}/static-map?runId=&dayNo=} → {@code image/png}</li>
 *   <li>{@code GET /api/trips/{id}/export?format=print&runId=} → {@code text/html}</li>
 *   <li>{@code GET /api/poi/search?...} → JSON 分页</li>
 * </ul>
 *
 * <p>三者都<b>复用既有服务</b>：静态图走 {@code AmapMapAdapter}（Key 只在服务端）、
 * 导出走 {@code ReportAppService}（只读快照）、检索走被缓存/限流装饰的
 * {@code PoiSearchService}。
 *
 * <h2>Key 红线</h2>
 * <p>响应、日志、异常都不含高德 Key；静态图只回图像字节。
 */
@RestController
@RequestMapping("/api")
public class MapExportController {

    private final StaticMapService staticMapService;
    private final ExportService exportService;
    private final PoiSearchAppService poiSearchAppService;

    public MapExportController(StaticMapService staticMapService,
                               ExportService exportService,
                               PoiSearchAppService poiSearchAppService) {
        this.staticMapService = staticMapService;
        this.exportService = exportService;
        this.poiSearchAppService = poiSearchAppService;
    }

    /**
     * 静态地图。
     *
     * @param id    行程 ID
     * @param runId 可选；缺省取该行程最近一次 run（与 report 一致）
     * @param dayNo 第几天，必填 1–7
     */
    @GetMapping("/trips/{id}/static-map")
    public ResponseEntity<byte[]> staticMap(
            @PathVariable Long id,
            @RequestParam(required = false) Long runId,
            @RequestParam Integer dayNo) {

        if (dayNo == null) {
            // 契约要求 dayNo 必填，缺失返回 40001（不是默认第 1 天）
            throw new com.journey.api.error.BizException(
                    com.journey.api.error.ErrorCode.BAD_REQUEST, "dayNo 必填，取值 1-7");
        }
        if (dayNo < 1 || dayNo > 7) {
            throw new com.journey.api.error.BizException(
                    com.journey.api.error.ErrorCode.BAD_REQUEST, "dayNo 必须在 1–7 之间");
        }
        // 契约 minimum: 1。不校验的话 runId=0/负数 会落到「run 不存在」被报成 40401，
        // 但那其实是参数错误（PR #48 评审阻塞项 5）。
        if (runId != null && runId < 1) {
            throw new com.journey.api.error.BizException(
                    com.journey.api.error.ErrorCode.BAD_REQUEST, "runId 必须 ≥ 1");
        }
        byte[] png = staticMapService.renderPng(id, runId, dayNo);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        headers.setContentLength(png.length);
        headers.set("X-Map-Size", StaticMapService.MAP_WIDTH + "x" + StaticMapService.MAP_HEIGHT);
        headers.set("Cache-Control", "no-store");
        String traceId = TraceIdContext.current();
        if (traceId != null) {
            headers.set(TraceIdContext.HEADER, traceId);
        }
        return new ResponseEntity<>(png, headers, org.springframework.http.HttpStatus.OK);
    }

    /**
     * 报告导出（打印用 HTML）。
     *
     * @param id     行程 ID
     * @param format 缺省 {@code print}；其它（含 {@code pdf}）→ 40001
     * @param runId  可选；缺省最近一次
     */
    @GetMapping("/trips/{id}/export")
    public ResponseEntity<byte[]> export(
            @PathVariable Long id,
            @RequestParam(required = false) String format,
            @RequestParam(required = false) Long runId) {

        String html = exportService.renderHtml(id, runId, format);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "html", StandardCharsets.UTF_8));
        headers.set("Content-Disposition",
                "inline; filename=\"journey-report-" + id + ".html\"");
        headers.set("Cache-Control", "no-store");
        String traceId = TraceIdContext.current();
        if (traceId != null) {
            headers.set(TraceIdContext.HEADER, traceId);
        }
        return new ResponseEntity<>(html.getBytes(StandardCharsets.UTF_8), headers,
                org.springframework.http.HttpStatus.OK);
    }

    /**
     * POI 检索（复用缓存 + 3QPS 出站限流）。
     *
     * <p>参数校验失败 40001；上游限流 42901；上游其它故障 50201。
     */
    @GetMapping("/poi/search")
    public ApiResponse<PoiSearchResponse> poiSearch(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Double centerLng,
            @RequestParam(required = false) Double centerLat,
            @RequestParam(required = false) Integer radius,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String types) {
        PoiSearchResponse data = poiSearchAppService.search(
                keyword, centerLng, centerLat, radius, page, size, city, types);
        return ApiResponse.ok(data);
    }
}