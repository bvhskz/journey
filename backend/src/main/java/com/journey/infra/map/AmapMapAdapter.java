package com.journey.infra.map;

import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.PoiSearchService;
import com.journey.domain.map.RouteProvider;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 高德 Web 服务适配器（B-3.6）。
 *
 * <p>实现 {@link PoiSearchService}（searchPoi / detail）与 {@link RouteProvider}
 * （direction），另外提供静态图代理路径 {@link #staticMapProxyPath(double, double, int, int)}
 * 与后端取图 {@link #staticMapPng(double, double, int, int)}。按详设「前端不直接持有第三方
 * Web Service Key」：对外只暴露不含 Key 的后端代理路径，Key 只在服务端取图请求中使用。
 *
 * <p><b>密钥红线</b>：Key 只从 {@code AMAP_KEY} 环境变量读取，不写入仓库、不写入
 * application.yml 默认值、不打印到日志；未配置时 {@link #available()} 返回 false，
 * 调用时抛 {@link MapServiceException}({@link UnknownReason#AMAP_TIMEOUT})，由规则转 unknown。
 *
 * <p><b>失败口径</b>：超时 / 连接失败 / 非 JSON / status≠1 且非配额限流 →
 * {@link UnknownReason#AMAP_TIMEOUT}；infocode 10003 / 10044 / 10045 →
 * {@link UnknownReason#AMAP_QUOTA}；10004 / 10014 / 10015 / 10019 / 10020 / 10021 →
 * {@link UnknownReason#RATE_LIMITED}。共 3 次尝试（首试 + 2 重试），指数退避。
 *
 * <p><b>边界</b>：缓存（L1/L2 + 负缓存）与 3 QPS 服务组限流由 D-3.7 在应用层装饰，
 * 本适配器本身不做缓存、不做限流、不写数据库。
 */
@Component
public class AmapMapAdapter implements PoiSearchService, RouteProvider {

    private static final Logger log = LoggerFactory.getLogger(AmapMapAdapter.class);

    private static final String DEFAULT_BASE_URL = "https://restapi.amap.com";
    private static final int DEFAULT_TIMEOUT_SECONDS = 5;
    private static final int DEFAULT_ATTEMPTS = 3;

    /** 当前生效的超时：配置服务优先，否则兜底。 */
    private Duration timeout() {
        if (configService != null) {
            return Duration.ofSeconds(Math.max(1, configService.amapTimeoutSeconds()));
        }
        return fallbackTimeout;
    }

    /** 当前生效的总尝试次数（含首次）。 */
    private int attempts() {
        if (configService != null) {
            return Math.max(1, configService.amapRetryTotalAttempts());
        }
        return fallbackAttempts;
    }

    private static final String OK_STATUS = "1";
    private static final String OK_INFOCODE = "10000";
    /** 高德文字检索单页最多 25 条；R1.1 默认只要 Top3。 */
    private static final int MAX_PAGE_SIZE = 25;

    private final String apiKey;
    private final String baseUrl;
    /** 兜底超时（配置服务不可用时使用）。 */
    private final Duration fallbackTimeout;
    /** 兜底总尝试次数。 */
    private final int fallbackAttempts;
    /** 阶段五 5.3：超时/重试从配置读，支持 reload 后热生效。 */
    private final com.journey.application.ConfigService configService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    /**
     * Spring 注入用构造；本类另有单测构造，必须显式标注，否则容器找不到无参构造。
     */
    @Autowired
    public AmapMapAdapter(
            @Value("${AMAP_KEY:}") String apiKey,
            @Value("${AMAP_BASE_URL:https://restapi.amap.com}") String baseUrl,
            @Value("${AMAP_TIMEOUT_SECONDS:5}") long timeoutSeconds,
            @Value("${AMAP_RETRY_ATTEMPTS:3}") int retryAttempts,
            ObjectMapper objectMapper,
            org.springframework.beans.factory.ObjectProvider<com.journey.application.ConfigService>
                    configServiceProvider) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = normalizeBase(baseUrl);
        // 兜底值（环境变量 / application.yml）；配置服务可用时以它为准，见 timeout()/attempts()
        this.fallbackTimeout = Duration.ofSeconds(Math.max(1, timeoutSeconds));
        this.fallbackAttempts = Math.max(1, retryAttempts);
        this.configService = configServiceProvider.getIfAvailable();
        this.objectMapper = objectMapper;
        // HttpClient 保持单例；每次请求用 per-request timeout，见 send()
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(this.fallbackTimeout)
                .build();
        // 只记录是否配置，绝不记录 Key 内容
        log.info("AMAP adapter ready: configured={}, base={}, fallbackTimeout={}s, fallbackAttempts={}",
                available(), this.baseUrl, this.fallbackTimeout.toSeconds(), this.fallbackAttempts);
    }

    /** 仅用于单测：可替换 baseUrl / HTTP 客户端，避免真实外网调用。 */
    AmapMapAdapter(String apiKey, String baseUrl, Duration timeout, int maxAttempts,
                   ObjectMapper objectMapper, HttpClient httpClient) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = normalizeBase(baseUrl);
        this.fallbackTimeout = timeout == null
                ? Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS) : timeout;
        this.fallbackAttempts = Math.max(1, maxAttempts);
        this.configService = null;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient == null ? HttpClient.newHttpClient() : httpClient;
    }

    public boolean available() {
        return !apiKey.isEmpty();
    }

    // ------------------------------------------------------------------ POI

    @Override
    public List<PoiCandidate> searchPoi(PoiSearchQuery query) {
        requireKey("searchPoi");
        if (query == null || query.keyword() == null || query.keyword().isBlank()) {
            throw new IllegalArgumentException("searchPoi: keyword must not be blank");
        }

        Map<String, String> params = new LinkedHashMap<>();
        params.put("keywords", query.keyword());
        params.put("key", apiKey);
        params.put("output", "json");

        boolean around = query.center() != null && query.radiusMeters() != null && query.radiusMeters() > 0;
        String path;
        if (around) {
            MapPoint center = query.center();
            requirePoint(center, "searchPoi center");
            params.put("location", location(center));
            params.put("radius", String.valueOf(query.radiusMeters()));
            params.put("offset", String.valueOf(clampLimit(query.limit())));
            path = "/v3/place/around";
        } else {
            // R1.2 需要跨城候选：有 city 时只作检索提示，不设 citylimit=true
            if (query.city() != null && !query.city().isBlank()) {
                params.put("city", query.city());
                params.put("citylimit", "false");
            }
            params.put("offset", String.valueOf(clampLimit(query.limit())));
            path = "/v3/place/text";
        }
        params.put("page", String.valueOf(Math.max(1, query.page())));
        if (!query.types().isEmpty()) {
            params.put("types", String.join("|", query.types()));
        }
        params.put("extensions", "all");

        JsonNode root = requestJson(path, params, "searchPoi");
        JsonNode pois = root.get("pois");
        List<PoiCandidate> out = new ArrayList<>();
        if (pois != null && pois.isArray()) {
            for (JsonNode poi : pois) {
                PoiCandidate candidate = toCandidate(poi);
                if (candidate != null) {
                    out.add(candidate);
                }
            }
        }
        return out; // 无匹配返回空列表，不返回 null
    }

    @Override
    public PoiCandidate detail(String amapPoiId) {
        requireKey("detail");
        if (amapPoiId == null || amapPoiId.isBlank()) {
            throw new IllegalArgumentException("detail: amapPoiId must not be blank");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("id", amapPoiId);
        params.put("key", apiKey);
        params.put("output", "json");
        params.put("extensions", "all");

        JsonNode root = requestJson("/v3/place/detail", params, "detail");
        JsonNode pois = root.get("pois");
        if (pois != null && pois.isArray() && !pois.isEmpty()) {
            return toCandidate(pois.get(0));
        }
        return null; // POI 不存在返回 null
    }

    // ---------------------------------------------------------------- ROUTE

    @Override
    public RouteResult direction(RouteQuery query) {
        requireKey("direction");
        if (query == null) {
            throw new IllegalArgumentException("direction: query must not be null");
        }
        MapPoint origin = query.origin();
        MapPoint destination = query.destination();
        requirePoint(origin, "direction origin");
        requirePoint(destination, "direction destination");

        String mode = query.transportMode() == null
                ? RouteQuery.DEFAULT_TRANSPORT_MODE
                : query.transportMode().trim().toUpperCase(Locale.ROOT);
        String path = switch (mode) {
            case "WALKING" -> "/v3/direction/walking";
            case "DRIVING" -> "/v3/direction/driving";
            case "TRANSIT" -> "/v3/direction/transit/integrated";
            default -> throw new IllegalArgumentException("direction: unsupported transportMode " + mode);
        };

        Map<String, String> params = new LinkedHashMap<>();
        params.put("origin", location(origin));
        params.put("destination", location(destination));
        params.put("key", apiKey);
        params.put("output", "json");
        if ("TRANSIT".equals(mode)) {
            // 公交详尽规划要求城市；缺失属于调用方参数错误（P2 建议），不是外部超时
            if (query.city() == null || query.city().isBlank()) {
                throw new IllegalArgumentException("direction: TRANSIT requires city");
            }
            params.put("city", query.city());
            params.put("cityd", query.city());
        }

        JsonNode root = requestJson(path, params, "direction");
        JsonNode route = root.get("route");
        JsonNode pathNode = route == null ? null : route.get("paths");

        // 高德路径字段是 route.paths（公交为 route.transits），duration 单位为秒。
        JsonNode chosen = null;
        if ("TRANSIT".equals(mode)) {
            JsonNode transits = route == null ? null : route.get("transits");
            if (transits != null && transits.isArray() && !transits.isEmpty()) {
                chosen = transits.get(0);
            }
        } else if (pathNode != null && pathNode.isArray() && !pathNode.isEmpty()) {
            chosen = pathNode.get(0);
        }
        // P1：高德成功但无可用路径属于「无路线」语义，返回 null 交给 D-3.7 记负缓存 30min；
        // 与真正的外部超时/限流（由 requestJson 抛 MapServiceException）区分开。
        if (chosen == null) {
            return null;
        }

        long durationSec = asLong(chosen.get("duration"));
        long distanceMeters = asLong(chosen.get("distance"));
        if ("TRANSIT".equals(mode) && distanceMeters <= 0 && route != null) {
            distanceMeters = asLong(route.get("distance"));
        }
        if (durationSec <= 0) {
            return null;
        }
        // 域接口口径：秒向上取整为分钟
        int durationMin = (int) Math.ceil(durationSec / 60.0);
        return new RouteResult(durationMin, (int) Math.min(distanceMeters, Integer.MAX_VALUE));
    }

    // ------------------------------------------------------------ STATIC MAP

    /**
     * 返回<b>不含 Key</b> 的后端静态图代理路径，供前端/报告页调用（P0-1）。
     *
     * <p>前端只持有此相对路径，由后端控制器接收后调用 {@link #staticMapPng} 取图；
     * 第三方 Web Service Key 永不下发到浏览器。本适配器不注册 HTTP 端点（属 D/C 接线）。
     *
     * @param zoom 缩放级别 3–17
     * @param size 宽×高，各不超过 1024
     */
    public String staticMapProxyPath(double lng, double lat, int zoom, int size) {
        validateStaticMap(zoom, size);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("lng", String.format(Locale.ROOT, "%.6f", lng));
        params.put("lat", String.format(Locale.ROOT, "%.6f", lat));
        params.put("zoom", String.valueOf(zoom));
        params.put("size", String.valueOf(size));
        return "/api/map/staticmap?" + encodeParams(params);
    }

    /**
     * 后端调用 {@code /v3/staticmap} 取图返回 PNG 字节（P0-1 替代暴露 Key 的 URL）。
     *
     * <p>Key 只在此处的服务端请求参数中出现；返回的是图片字节，不含任何 Key。
     * 静态图不落库、不走缓存；错误码复用 {@link #requestBytes} 的统一映射。
     */
    public byte[] staticMapPng(double lng, double lat, int zoom, int size) {
        return staticMapPng(lng, lat, zoom, size, size, List.of(), false);
    }

    /**
     * 显式宽高、无标点：与 D 侧同签名重载对齐，避免合并冲突（B-5.2 复审 5.3）。
     */
    public byte[] staticMapPng(double lng, double lat, int zoom, int width, int height) {
        return staticMapPng(lng, lat, zoom, width, height, List.of(), false);
    }

    /**
     * B-5.2 返修：支持显式宽高 + 当天点位标点与顺序连线（规划确认统一 800×560）。
     *
     * <p><b>参数格式按高德静态图官方文档（lbs.amap.com/api/webservice/guide/api/staticmaps）核对：</b>
     * <ul>
     *   <li>{@code size=宽*高}（星号，非 x），最大 1024*1024；</li>
     *   <li>{@code markers=large,,N:lng,lat|...}——样式段为 size,color,label 三段，
     *       color 留空、label 用 orderNo（1..9 单字符），点间用 {@code |} 分隔；</li>
     *   <li>{@code paths=5,0x0000FF,1,,:lng,lat;lng,lat}——参数名为复数 paths，
     *       样式段为 weight,color,transparency,fillcolor,fillTransparency，点间用 {@code ;}；</li>
     *   <li>单点（含 C03 一日游）不发送 paths——连线无意义且高德要求至少 2 点。</li>
     * </ul>
     * 四参 {@link #staticMapPng(double, double, int, int)} 保持正方形、无标点/连线语义；
     * Key 仅出现在服务端请求参数中，不进代理路径。
     *
     * @param width  图宽（px，1–1024）
     * @param height 图高（px，1–1024）
     * @param markers 当天点位，顺序即 orderNo；可为 {@code List.of()} 表示不标点
     * @param drawPath 是否按 markers 顺序连线（仅 points≥2 时生效）
     */
    public byte[] staticMapPng(double lng, double lat, int zoom,
                               int width, int height,
                               List<MapPoint> markers, boolean drawPath) {
        requireKey("staticMapPng");
        validateStaticMap(zoom, width, height);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("location", String.format(Locale.ROOT, "%.6f,%.6f", lng, lat));
        params.put("zoom", String.valueOf(zoom));
        params.put("size", width + "*" + height);
        List<MapPoint> points = markers == null ? List.of() : markers;
        if (!points.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            StringBuilder path = new StringBuilder();
            for (int i = 0; i < points.size(); i++) {
                MapPoint p = points.get(i);
                requirePoint(p, "staticMap marker[" + (i + 1) + "]");
                String ll = String.format(Locale.ROOT, "%.6f,%.6f", p.lng(), p.lat());
                if (i > 0) {
                    sb.append('|');
                    path.append(';');
                }
                sb.append("large,,").append(i + 1).append(':').append(ll);
                path.append(ll);
            }
            params.put("markers", sb.toString());
            // 单点（C03）不发 path；≥2 点才连线，避免高德对单点折线报错
            if (drawPath && points.size() >= 2) {
                params.put("paths", "5,0x0000FF,1,,:" + path);
            }
        }
        params.put("key", apiKey);
        return requestBytes("/v3/staticmap", params, "staticMapPng");
    }

    /**
     * 静态地图（<b>指定宽高</b>）。
     *
     * <p>高德静态图的 {@code size} 参数是 {@code 宽x高}，可以非正方形。
     * 之前的单 {@code size} 重载实际发的是 {@code size x size}（正方形），
     * 与「800×560」的约定不符（PR #48 评审阻塞项 5；规划 2026-12-16 确认画布为 800×560）。
     *
     * @param width  宽（px），1–1024
     * @param height 高（px），1–1024
     */
    public byte[] staticMapPng(double lng, double lat, int zoom, int width, int height) {
        requireKey("staticMapPng");
        validateStaticMap(zoom, width);
        validateStaticMap(zoom, height);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("location", String.format(Locale.ROOT, "%.6f,%.6f", lng, lat));
        params.put("zoom", String.valueOf(zoom));
        params.put("size", width + "x" + height);
        params.put("key", apiKey);
        return requestBytes("/v3/staticmap", params, "staticMapPng");
    }

    private static void validateStaticMap(int zoom, int size) {
        validateStaticMap(zoom, size, size);
    }

    private static void validateStaticMap(int zoom, int width, int height) {
        if (zoom < 3 || zoom > 17
                || width <= 0 || width > 1024 || height <= 0 || height > 1024) {
            throw new IllegalArgumentException("staticMap: invalid zoom or size");
        }
    }

    // --------------------------------------------------------------- helpers

    /** 统一 HTTP GET + 3 次尝试 + 错误码映射。 */
    private JsonNode requestJson(String path, Map<String, String> params, String operation) {
        URI uri = URI.create(baseUrl + path + "?" + encodeParams(params));
        MapServiceException last = null;

        int maxAttempts = attempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(uri)
                        .timeout(timeout())
                        .GET()
                        .build();
                HttpResponse<String> response = httpClient.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

                int statusCode = response.statusCode();
                if (statusCode == 429) {
                    throw new HttpFailure(UnknownReason.RATE_LIMITED,
                            "http 429", null);
                }
                if (statusCode / 100 != 2) {
                    throw new HttpFailure(UnknownReason.AMAP_TIMEOUT,
                            "http " + statusCode, null);
                }

                JsonNode root;
                try {
                    root = objectMapper.readTree(response.body());
                } catch (JacksonException ex) {
                    throw new HttpFailure(UnknownReason.AMAP_TIMEOUT,
                            "unparseable response", ex);
                }

                String amapStatus = text(root.get("status"));
                String infoCode = text(root.get("infocode"));
                if (OK_STATUS.equals(amapStatus) || OK_INFOCODE.equals(infoCode)) {
                    return root;
                }
                // 业务级失败（配额/限流/KEY 错误）不重试
                throw new MapServiceException(reasonOf(infoCode),
                        operation + " rejected: status=" + amapStatus + " infocode=" + infoCode);
            } catch (HttpFailure ex) {
                last = new MapServiceException(ex.reason,
                        operation + " failed: " + ex.getMessage(), ex.cause);
                // 限流在 HTTP 层已给出明确原因，不再重试；超时/5xx/解析失败重试
                if (ex.reason == UnknownReason.RATE_LIMITED) {
                    throw last;
                }
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            } catch (java.net.http.HttpTimeoutException ex) {
                last = new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                        operation + " timeout after " + timeout().toSeconds() + "s", ex);
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                        operation + " interrupted", ex);
            } catch (java.io.IOException ex) {
                last = new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                        operation + " io error: " + ex.getClass().getSimpleName(), ex);
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            }
        }
        throw last == null
                ? new MapServiceException(UnknownReason.AMAP_TIMEOUT, operation + " failed")
                : last;
    }

    /** 二进制 GET（静态图）：统一 3 次尝试 + HTTP 错误码映射；高德成功返回图片字节。 */
    private byte[] requestBytes(String path, Map<String, String> params, String operation) {
        URI uri = URI.create(baseUrl + path + "?" + encodeParams(params));
        MapServiceException last = null;
        int maxAttempts = attempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout()).GET().build();
                HttpResponse<byte[]> response = httpClient.send(request,
                        HttpResponse.BodyHandlers.ofByteArray());
                int statusCode = response.statusCode();
                if (statusCode == 429) {
                    throw new HttpFailure(UnknownReason.RATE_LIMITED, "http 429", null);
                }
                if (statusCode / 100 != 2) {
                    throw new HttpFailure(UnknownReason.AMAP_TIMEOUT, "http " + statusCode, null);
                }
                return response.body();
            } catch (HttpFailure ex) {
                last = new MapServiceException(ex.reason,
                        operation + " failed: " + ex.getMessage(), ex.cause);
                if (ex.reason == UnknownReason.RATE_LIMITED) {
                    throw last;
                }
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            } catch (java.net.http.HttpTimeoutException ex) {
                last = new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                        operation + " timeout after " + timeout().toSeconds() + "s", ex);
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                        operation + " interrupted", ex);
            } catch (java.io.IOException ex) {
                last = new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                        operation + " io error: " + ex.getClass().getSimpleName(), ex);
                if (attempt < maxAttempts) {
                    backoff(attempt);
                }
            }
        }
        throw last == null
                ? new MapServiceException(UnknownReason.AMAP_TIMEOUT, operation + " failed")
                : last;
    }

    private void backoff(int attempt) {
        try {
            Thread.sleep(100L * attempt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                    "AMAP backoff interrupted", ex);
        }
    }

    private void requireKey(String operation) {
        if (apiKey.isEmpty()) {
            throw new MapServiceException(UnknownReason.AMAP_TIMEOUT,
                    operation + ": AMAP_KEY not configured");
        }
    }

    private static void requirePoint(MapPoint point, String label) {
        if (point == null || point.lng() == null || point.lat() == null) {
            throw new IllegalArgumentException(label + " requires lng/lat");
        }
    }

    private static String location(MapPoint point) {
        return String.format(Locale.ROOT, "%.6f,%.6f", point.lng(), point.lat());
    }

    private static int clampLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return PoiSearchQuery.DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_PAGE_SIZE);
    }

    private static String normalizeBase(String baseUrl) {
        String base = baseUrl == null || baseUrl.isBlank()
                ? DEFAULT_BASE_URL : baseUrl.trim();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private static String encodeParams(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            if (!first) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
            first = false;
        }
        return sb.toString();
    }

    private static UnknownReason reasonOf(String infoCode) {
        if ("10003".equals(infoCode) || "10044".equals(infoCode) || "10045".equals(infoCode)) {
            return UnknownReason.AMAP_QUOTA;
        }
        if ("10004".equals(infoCode) || "10014".equals(infoCode) || "10015".equals(infoCode)
                || "10019".equals(infoCode) || "10020".equals(infoCode) || "10021".equals(infoCode)) {
            return UnknownReason.RATE_LIMITED;
        }
        return UnknownReason.AMAP_TIMEOUT;
    }

    private static PoiCandidate toCandidate(JsonNode poi) {
        if (poi == null || poi.isNull()) {
            return null;
        }
        String id = text(poi.get("id"));
        String name = text(poi.get("name"));
        if (id == null || name == null) {
            return null;
        }
        Double[] lngLat = parseLocation(text(poi.get("location")));
        // 高德 POI 字段：province / pname（省）、cityname（市）、adcode（区县码）
        String province = firstText(poi, "province", "pname");
        String city = firstText(poi, "cityname", "city");
        String adcode = firstText(poi, "adcode", "citycode");
        return new PoiCandidate(
                id, name, province, city, adcode,
                lngLat[0], lngLat[1],
                firstText(poi, "type", "typedesc"),
                text(poi.get("typecode")),
                text(poi.get("address"))
        );
    }

    private static Double[] parseLocation(String raw) {
        if (raw == null) {
            return new Double[]{null, null};
        }
        String[] parts = raw.split(",", 2);
        if (parts.length != 2) {
            return new Double[]{null, null};
        }
        try {
            return new Double[]{Double.parseDouble(parts[0].trim()), Double.parseDouble(parts[1].trim())};
        } catch (NumberFormatException ex) {
            return new Double[]{null, null};
        }
    }

    private static String firstText(JsonNode node, String... keys) {
        for (String key : keys) {
            String value = text(node.get(key));
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asString();
        return value == null || value.isBlank() ? null : value;
    }

    private static long asLong(JsonNode node) {
        if (node == null || node.isNull()) {
            return 0L;
        }
        try {
            return node.isNumber() ? node.longValue() : Long.parseLong(node.asString().trim());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /** 内部标记：哪些 HTTP/解析失败需要重试。 */
    private static final class HttpFailure extends Exception {
        private final UnknownReason reason;
        private final Throwable cause;

        HttpFailure(UnknownReason reason, String message, Throwable cause) {
            super(message);
            this.reason = reason;
            this.cause = cause;
        }
    }
}
