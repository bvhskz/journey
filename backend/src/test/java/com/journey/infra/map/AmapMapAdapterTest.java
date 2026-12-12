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

    @BeforeEach
    void startServer() throws IOException {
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
        int n = hits.incrementAndGet();
        String response = responder.apply(n, exchange.getRequestURI().getPath(), parseQuery(raw));
        byte[] body = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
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
        assertThatThrownBy(() -> adapter("k").direction(new RouteQuery(
                new MapPoint(113.1, 23.1), new MapPoint(113.2, 23.2), null, null)))
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.AMAP_TIMEOUT);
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
    void staticMapUrlContainsKeyAndBounds() {
        String url = adapter("secret").staticMapUrl(113.245448, 23.12715, 15, 400);
        assertThat(url).startsWith(baseUrl + "/v3/staticmap?")
                .contains("location=113.245448%2C23.127150")
                .contains("zoom=15")
                .contains("size=400x400")
                .contains("key=secret");
        assertThatThrownBy(() -> adapter("k").staticMapUrl(113.2, 23.1, 2, 400))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
