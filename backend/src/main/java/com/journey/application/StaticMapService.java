package com.journey.application;

import com.journey.api.error.BizException;
import com.journey.api.error.ErrorCode;
import com.journey.domain.map.MapServiceException;
import com.journey.infra.map.AmapMapAdapter;
import com.journey.infra.entity.ValidationRunEntity;
import com.journey.infra.repository.ValidationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 静态地图代理（阶段五 5.3，契约 v5.0.0 {@code GET /api/trips/{id}/static-map}）。
 *
 * <h2>数据来源</h2>
 * <p><b>只读 run 的 {@code report_snapshot}</b>，不 join 当前 trip / 知识库 / 缓存、不重算。
 * 这条约束保证「历史报告看到的地图」和「当时的报告」是同一份数据。
 *
 * <h2>Key 红线</h2>
 * <p>高德 Key 只在服务端取图请求里使用，<b>不出现在响应、日志、异常里</b>。
 * 调用方拿到的就是 PNG 字节。
 *
 * <h2>失败口径</h2>
 * <p>行程/run/天不存在、该天无坐标、上游失败、未配置 Key —— 一律 40401（契约要求统一错误体）。
 */
@Service
public class StaticMapService {

    private static final Logger log = LoggerFactory.getLogger(StaticMapService.class);

    /** 与 C 约定的图幅（宽×高），写入交接说明。 */
    public static final int MAP_WIDTH = 750;
    public static final int MAP_HEIGHT = 400;
    /** 高德静态图默认缩放级别。 */
    private static final int DEFAULT_ZOOM = 14;
    /** 经纬度跨度 → zoom 的粗略换算步长（每 0.02 度降一级）。 */
    private static final double ZOOM_STEP_DEGREE = 0.02;

    private final ValidationRunRepository runRepository;
    private final ObjectProvider<AmapMapAdapter> mapAdapterProvider;
    private final ObjectMapper objectMapper;

    public StaticMapService(ValidationRunRepository runRepository,
                            ObjectProvider<AmapMapAdapter> mapAdapterProvider,
                            ObjectMapper objectMapper) {
        this.runRepository = runRepository;
        this.mapAdapterProvider = mapAdapterProvider;
        this.objectMapper = objectMapper;
    }

    /**
     * 取某天行程的静态地图 PNG。
     *
     * @param tripId 行程 ID
     * @param runId  run ID，{@code null} 表示取该行程最近一次 run（与 report 一致）
     * @param dayNo 第几天（1–7）
     * @return PNG 字节
     * @throws BizException 40401：run/天不存在、该天无坐标、上游失败、未配置 Key
     */
    public byte[] renderPng(Long tripId, Long runId, int dayNo) {
        ValidationRunEntity run = resolveRun(tripId, runId);

        List<double[]> coords = itemCoordinatesOfDay(run.getReportSnapshot(), dayNo);
        if (coords.isEmpty()) {
            throw notFound("该天没有可绘制的坐标");
        }

        double[] center = centerOf(coords);
        int zoom = zoomOf(coords);

        AmapMapAdapter adapter = mapAdapterProvider.getIfAvailable();
        if (adapter == null) {
            throw notFound("地图服务不可用");
        }
        try {
            byte[] png = adapter.staticMapPng(center[0], center[1], zoom, MAP_WIDTH);
            if (png == null || png.length == 0) {
                throw notFound("地图服务返回空图");
            }
            return png;
        } catch (MapServiceException ex) {
            // 只记录异常类型与原因码，绝不打 Key / 完整 URL
            log.warn("Static map upstream failed: {} ({})", ex.getClass().getSimpleName(),
                    ex.getMessage());
            throw notFound("地图服务暂时不可用");
        }
    }

    // ------------------------------------------------------------ 数据解析

    /** 解析 run：显式 runId 优先，否则取该行程最近一次。 */
    private ValidationRunEntity resolveRun(Long tripId, Long runId) {
        if (runId != null) {
            return runRepository.findByIdAndTripId(runId, tripId)
                    .orElseThrow(() -> notFound("运行不存在"));
        }
        return runRepository.findFirstByTripIdOrderByIdDesc(tripId)
                .orElseThrow(() -> notFound("该行程还没有运行记录"));
    }

    /**
     * 从 report_snapshot 取某天所有 item 的坐标。
     *
     * <p>只读快照，不 join 任何当前数据——保证与历史报告一致。
     */
    List<double[]> itemCoordinatesOfDay(String reportSnapshot, int dayNo) {
        java.util.List<double[]> result = new java.util.ArrayList<>();
        if (reportSnapshot == null || reportSnapshot.isBlank()) {
            return result;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(reportSnapshot);
        } catch (RuntimeException ex) {
            return result;
        }
        JsonNode days = root.path("days");
        if (!days.isArray()) {
            return result;
        }
        for (JsonNode day : days) {
            if (day.path("dayNo").asInt(Integer.MIN_VALUE) != dayNo) {
                continue;
            }
            JsonNode items = day.path("items");
            if (!items.isArray()) {
                continue;
            }
            for (JsonNode item : items) {
                JsonNode lngNode = item.path("lng");
                JsonNode latNode = item.path("lat");
                if (lngNode.isNumber() && latNode.isNumber()) {
                    result.add(new double[]{lngNode.asDouble(), latNode.asDouble()});
                }
            }
        }
        return result;
    }

    /** 所有坐标的几何中心（简单取均值；图幅小、点少，够用）。 */
    public static double[] centerOf(List<double[]> coords) {
        double sumLng = 0;
        double sumLat = 0;
        for (double[] c : coords) {
            sumLng += c[0];
            sumLat += c[1];
        }
        return new double[]{sumLng / coords.size(), sumLat / coords.size()};
    }

    /**
     * 按坐标跨度估算缩放级别。
     *
     * <p>跨度越大 → zoom 越小（看得越远）。{@link #DEFAULT_ZOOM} 为单点/近距离时的基准。
     */
    public static int zoomOf(List<double[]> coords) {
        if (coords.size() <= 1) {
            return DEFAULT_ZOOM;
        }
        double minLng = coords.stream().mapToDouble(c -> c[0]).min().orElse(0);
        double maxLng = coords.stream().mapToDouble(c -> c[0]).max().orElse(0);
        double minLat = coords.stream().mapToDouble(c -> c[1]).min().orElse(0);
        double maxLat = coords.stream().mapToDouble(c -> c[1]).max().orElse(0);
        double span = Math.max(maxLng - minLng, maxLat - minLat);
        int zoom = DEFAULT_ZOOM - (int) Math.floor(span / ZOOM_STEP_DEGREE);
        return Math.max(3, Math.min(DEFAULT_ZOOM, zoom));
    }

    private static BizException notFound(String message) {
        return new BizException(ErrorCode.NOT_FOUND, message);
    }

    /** 供控制器组装响应头用的图幅信息。 */
    public static Map<String, String> sizeHeaders() {
        return Map.of("X-Map-Size", MAP_WIDTH + "x" + MAP_HEIGHT);
    }
}