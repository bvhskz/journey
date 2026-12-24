package com.journey.infra.map;

import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapPoint;
import com.journey.domain.map.MapServiceException;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * B-3.6 高德适配器单测：本地 HttpServer 投影高德响应，不连外网、不依赖真实 Key。
 */
class AmapMapAdapterTest {

    private HttpServer server;
    private String baseUrl;
    private final List<String> receivedPaths = new ArrayList<>();
    private final List<Map<String, String>> receivedQueries = new ArrayList<>();
    private final AtomicInteger hits = new AtomicInteger();
    private volatile int forceStatus = 200;
    private volatile int delayMs = 0;
    private volatile byte[] rawBytes = null;

    @BeforeEach
    void startServer() throws IOException {
        forceStatus = 200;
        delayMs = 0;
        rawBytes = null;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String raw = exchange.getRequestURI().getRawQuery();
        receivedPaths.add(exchange.getRequestURI().getPath());
        receivedQueries.add(parseQuery(raw));
        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        int n = hits.incrementAndGet();
        byte[] body;
        if (rawBytes != null) {
            body = rawBytes;
        } else {
            String response = responder.apply(n, exchange.getRequestURI().getPath(), parseQuery(raw));
            body = response.getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(forceStatus, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @FunctionalInterface
    private interface Responder {
        String apply(int hit, String path, Map<String, String> query);
    }

    private Responder responder = (hit, path, query) -> ok("{}");

    private AmapMapAdapter adapter(String key) {
        return new AmapMapAdapter(key, baseUrl, Duration.ofSeconds(2), 3,
                new ObjectMapper(), java.net.http.HttpClient.newHttpClient());
    }

    private static String ok(String body) {
        return "{\"status\":\"1\",\"info\":\"OK\",\"infocode\":\"10000\"," + body + "}";
    }

    private static String error(String infoCode) {
        return "{\"status\":\"0\",\"info\":\"ERR\",\"infocode\":\"" + infoCode + "\"}";
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            if (i < 0) {
                continue;
            }
            out.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    // ------------------------------------------------------------ searchPoi

    @Test
    void searchPoiMapsTextResultAndKeepsTopN() {
        responder = (hit, path, query) -> ok("""
                "pois":[
                  {"id":"B001","name":"陈家祠","province":"广东省","cityname":"广州市",
                   "adcode":"440103","location":"113.245448,23.127150",
                   "type":"风景名胜","typecode":"140100","address":"中山七路"},
                  {"id":"B002","name":"陈家祠地铁站","province":"广东省","cityname":"广州市",
                   "adcode":"440103","location":"113.246000,23.128000",
                   "type":"地铁站","typecode":"150500","address":""}
                ]""");

        List<PoiCandidate> candidates = adapter("test-key").searchPoi(
                new PoiSearchQuery("陈家祠", "广州", List.of(), null, null, 1, 3));

        assertThat(candidates).hasSize(2);
        PoiCandidate first = candidates.get(0);
        assertThat(first.amapPoiId()).isEqualTo("B001");
        assertThat(first.name()).isEqualTo("陈家祠");
        assertThat(first.provinceName()).isEqualTo("广东省");
        assertThat(first.cityName()).isEqualTo("广州市");
        assertThat(first.cityAdcode()).isEqualTo("440103");
        assertThat(first.lng()).isEqualTo(113.245448);
        assertThat(first.lat()).isEqualTo(23.127150);
        assertThat(first.typecode()).isEqualTo("140100");
        assertThat(receivedPaths).containsExactly("/v3/place/text");
        assertThat(receivedQueries.get(0))
                .containsEntry("keywords", "陈家祠")
                .containsEntry("city", "广州")
                .containsEntry("citylimit", "false")
                .containsEntry("offset", "3")
                .containsEntry("key", "test-key");
    }

    @Test
    void searchPoiUsesAroundEndpointWhenCenterAndRadiusGiven() {
        responder = (hit, path, query) -> ok("\"pois\":[]");
        assertThat(adapter("k").searchPoi(new PoiSearchQuery(
                "博物馆", "广州", List.of("140100"), new MapPoint(113.26, 23.13), 3000, 2, 5))).isEmpty();
        assertThat(receivedPaths).containsExactly("/v3/place/around");
        assertThat(receivedQueries.get(0))
                .containsEntry("location", "113.260000,23.130000")
                .containsEntry("radius", "3000")
                .containsEntry("types", "140100")
                .containsEntry("page", "2")
                .containsEntry("offset", "5");
    }

    @Test
    void searchPoiToleratesArrayValuedFieldsFromAmap() {
        // 高德对部分关键词（如 番禺/化龙）返回 [] 数组字段；text() 不得因 ArrayNode.asString() 抛 500
        responder = (hit, path, query) -> ok("""
                "pois":[
                  {"id":"B001","name":"番禺","province":[],"cityname":[],"adcode":[],
                   "location":"113.3,22.9","type":[],"typecode":[],"address":[]}
                ]""");

        List<PoiCandidate> candidates = adapter("k").searchPoi(
                new PoiSearchQuery("番禺", "广州", List.of(), null, null, 1, 3));

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).name()).isEqualTo("番禺");
        assertThat(candidates.get(0).provinceName()).isNull();
        assertThat(candidates.get(0).typecode()).isNull();
    }

    @Test
    void searchPoiNoMatchReturnsEmptyList() {
        responder = (hit, path, query) -> ok("\"pois\":[]");
        assertThat(adapter("k").searchPoi(new PoiSearchQuery("不存在", null, null, null, null, null, null))).isEmpty();
    }

    @Test
    void detailReturnsNullWhenPoiMissing() {
        responder = (hit, path, query) -> ok("\"pois\":[]");
        assertThat(adapter("k").detail("B_NOT_FOUND")).isNull();
        assertThat(receivedPaths).containsExactly("/v3/place/detail");
        assertThat(receivedQueries.get(0)).containsEntry("id", "B_NOT_FOUND");
    }

    // ------------------------------------------------------------- direction

    @Test
    void directionWalkingCeilsSecondsAndReadsRoutePaths() {
        responder = (hit, path, query) -> ok("""
                "route":{"paths":[{"duration":"1892","distance":"2365"}]}""");
        RouteResult result = adapter("k").direction(new RouteQuery(
                new MapPoint(113.245448, 23.12715), new MapPoint(113.237495, 23.114821),
                "WALKING", "广州"));
        assertThat(result.durationMin()).isEqualTo(32);
        assertThat(result.distanceMeters()).isEqualTo(2365);
        assertThat(receivedPaths).containsExactly("/v3/direction/walking");
        assertThat(receivedQueries.get(0))
                .containsEntry("origin", "113.245448,23.127150")
                .containsEntry("destination", "113.237495,23.114821");
    }

    @Test
    void directionDrivingUsesDrivingEndpoint() {
        responder = (hit, path, query) -> ok("""
                "route":{"paths":[{"duration":"2333","distance":"11573"}]}""");
        RouteResult result = adapter("k").direction(new RouteQuery(
                new MapPoint(113.244611, 23.108002), new MapPoint(113.324521, 23.106428),
                "DRIVING", "广州"));
        assertThat(result.durationMin()).isEqualTo(39);
        assertThat(receivedPaths).containsExactly("/v3/direction/driving");
    }

    @Test
    void directionTransitUsesTransitsAndCity() {
        responder = (hit, path, query) -> ok("""
                "route":{"distance":"9000","transits":[{"duration":"2700","distance":"9000"}]}""");
        RouteResult result = adapter("k").direction(new RouteQuery(
                new MapPoint(113.244611, 23.108002), new MapPoint(113.324521, 23.106428),
                "TRANSIT", "广州"));
        assertThat(result.durationMin()).isEqualTo(45);
        assertThat(receivedPaths).containsExactly("/v3/direction/transit/integrated");
        assertThat(receivedQueries.get(0)).containsEntry("city", "广州").containsEntry("cityd", "广州");
    }

    @Test
    void directionDefaultsToTransitAndRequiresCity() {
        // P2：缺 city 是调用方参数错误，不再是 AMAP_TIMEOUT
        assertThatThrownBy(() -> adapter("k").direction(new RouteQuery(
                new MapPoint(113.1, 23.1), new MapPoint(113.2, 23.2), null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void directionNoRouteReturnsNull() {
        // P1：高德成功但无路径 → null（D-3.7 记负缓存），不是异常
        responder = (hit, path, query) -> ok("\"route\":{\"paths\":[]}");
        assertThat(adapter("k").direction(new RouteQuery(
                new MapPoint(113.1, 23.1), new MapPoint(113.2, 23.2), "WALKING", "广州"))).isNull();

        responder = (hit, path, query) -> ok("\"route\":{\"transits\":[]}");
        assertThat(adapter("k").direction(new RouteQuery(
                new MapPoint(113.1, 23.1), new MapPoint(113.2, 23.2), "TRANSIT", "广州"))).isNull();
    }

    // --------------------------------------------------------------- failures

    @Test
    void quotaAndRateLimitMapToUnknownReasons() {
        responder = (hit, path, query) -> error("10003");
        assertThatThrownBy(() -> adapter("k").searchPoi(new PoiSearchQuery("x", null, null, null, null, null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_QUOTA);

        responder = (hit, path, query) -> error("10004");
        assertThatThrownBy(() -> adapter("k").searchPoi(new PoiSearchQuery("x", null, null, null, null, null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.RATE_LIMITED);
    }

    @Test
    void badKeyMapsToTimeout() {
        responder = (hit, path, query) -> error("10001");
        assertThatThrownBy(() -> adapter("k").searchPoi(new PoiSearchQuery("x", null, null, null, null, null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);
    }

    @Test
    void missingKeyThrowsWithoutCallingRemote() {
        assertThatThrownBy(() -> adapter("").searchPoi(new PoiSearchQuery("x", null, null, null, null, null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);
        assertThat(receivedPaths).isEmpty();
    }

    @Test
    void serverErrorRetriesThenMapsToTimeout() {
        forceStatus = 500;
        assertThatThrownBy(() -> adapter("k").searchPoi(
                new PoiSearchQuery("x", null, null, null, null, null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);
        assertThat(hits.get()).isEqualTo(3); // 首试 + 2 重试
    }

    @Test
    void timeoutRetriesThenMapsToTimeout() {
        delayMs = 600; // 超过 adapter 的 2s? 不，用更短超时单独构造
        AmapMapAdapter shortAdapter = new AmapMapAdapter("k", baseUrl,
                Duration.ofMillis(80), 2, new ObjectMapper(), java.net.http.HttpClient.newHttpClient());
        assertThatThrownBy(() -> shortAdapter.searchPoi(
                new PoiSearchQuery("x", null, null, null, null, null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);
    }

    @Test
    void retrySucceedsAfterParseFailure() {
        responder = new Responder() {
            @Override
            public String apply(int hit, String path, Map<String, String> query) {
                return hit < 3 ? "not-json" : ok("\"pois\":[{\"id\":\"B1\",\"name\":\"恢复\"}]");
            }
        };
        List<PoiCandidate> result = adapter("k").searchPoi(
                new PoiSearchQuery("x", null, null, null, null, null, null));
        assertThat(result).extracting(PoiCandidate::amapPoiId).containsExactly("B1");
        assertThat(hits.get()).isEqualTo(3);
    }

    // ------------------------------------------------------------- staticMap

    @Test
    void staticMapProxyPathNeverContainsKey() {
        // P0-1：对外路径不含 Key；Key 只留在服务端取图请求里
        String path = adapter("secret").staticMapProxyPath(113.245448, 23.12715, 15, 400);
        assertThat(path).startsWith("/api/map/staticmap?")
                .contains("lng=113.245448")
                .contains("lat=23.127150")
                .contains("zoom=15")
                .contains("size=400")
                .doesNotContain("key")
                .doesNotContain("secret");
        assertThatThrownBy(() -> adapter("k").staticMapProxyPath(113.2, 23.1, 2, 400))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void staticMapPngFetchesBytesWithKeyServerSide() {
        rawBytes = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        byte[] png = adapter("secret").staticMapPng(113.245448, 23.12715, 15, 400);
        assertThat(png).containsExactly(rawBytes);
        assertThat(receivedPaths).containsExactly("/v3/staticmap");
        // Key 出现在发往高德的服务端请求中，但绝不在返回值里
        assertThat(receivedQueries.get(0)).containsEntry("key", "secret")
                .containsEntry("size", "400*400")
                .containsEntry("location", "113.245448,23.127150");
        assertThat(png).doesNotContain("secret".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void staticMapPngMapsHttpErrors() {
        forceStatus = 503;
        assertThatThrownBy(() -> adapter("k").staticMapPng(113.2, 23.1, 15, 400))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);
        assertThat(hits.get()).isEqualTo(3);
    }

    @Test
    void staticMapPngWithMarkersAndPathUses800x560AndOrderNo() {
        // B-5.2 返修：800×560 + markers 按 orderNo 编号 + path 顺序连线
        rawBytes = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        List<MapPoint> markers = List.of(
                new MapPoint(113.251000, 23.118000),
                new MapPoint(113.260000, 23.127000),
                new MapPoint(113.270000, 23.130000));
        byte[] png = adapter("secret").staticMapPng(113.26, 23.12, 15, 800, 560, markers, true);

        assertThat(png).containsExactly(rawBytes);
        assertThat(receivedPaths).containsExactly("/v3/staticmap");
        Map<String, String> q = receivedQueries.get(0);
        assertThat(q)
                .containsEntry("size", "800*560")
                .containsEntry("markers",
                        "large,,1:113.251000,23.118000|large,,2:113.260000,23.127000|large,,3:113.270000,23.130000")
                .containsEntry("paths",
                        "5,0x0000FF,1,,:113.251000,23.118000;113.260000,23.127000;113.270000,23.130000")
                .containsEntry("key", "secret");
        // Key 只在服务端请求；返回图片字节不含 Key
        assertThat(png).doesNotContain("secret".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void staticMapPngWithMarkersWithoutPathOmitsPathParam() {
        rawBytes = new byte[]{1, 2, 3};
        adapter("k").staticMapPng(113.26, 23.12, 15, 800, 560,
                List.of(new MapPoint(113.251000, 23.118000)), false);
        Map<String, String> q = receivedQueries.get(0);
        assertThat(q).containsEntry("size", "800*560")
                .containsEntry("markers", "large,,1:113.251000,23.118000");
        assertThat(q).doesNotContainKey("paths");
    }

    @Test
    void staticMapPngSinglePointNeverSendsPathEvenWhenDrawPathTrue() {
        // C03 一日游单点：即使 drawPath=true 也不发送 paths（高德要求至少 2 点连线）
        rawBytes = new byte[]{1, 2, 3};
        adapter("k").staticMapPng(113.251, 23.118, 15, 800, 560,
                List.of(new MapPoint(113.251000, 23.118000)), true);
        Map<String, String> q = receivedQueries.get(0);
        assertThat(q).containsEntry("size", "800*560")
                .containsEntry("markers", "large,,1:113.251000,23.118000");
        assertThat(q).doesNotContainKey("paths");
    }

    @Test
    void staticMapPngValidatesWidthAndHeight() {
        assertThatThrownBy(() -> adapter("k").staticMapPng(113.2, 23.1, 15, 0, 560, List.of(), false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> adapter("k").staticMapPng(113.2, 23.1, 15, 800, 2000, List.of(), false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
