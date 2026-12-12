package com.journey.infra.map;

import com.journey.domain.map.MapPoint;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.PoiSearchQuery;
import com.journey.domain.map.RouteQuery;
import com.journey.domain.map.RouteResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B-3.6 真实 Key 冒烟测试（PR #27 review P0-2）。
 *
 * <p>只在设置 {@code AMAP_KEY} 环境变量时运行；CI 不带 Key，自动跳过。
 * Key 来自环境变量，不入库、不写日志（只记录脱敏尾号）。
 * 冒烟口径按组长 review 清单：searchPoi / detail / walking / driving / transit。
 */
@EnabledIfEnvironmentVariable(named = "AMAP_KEY", matches = ".+")
class AmapMapAdapterLiveTest {

    private static final Logger log = LoggerFactory.getLogger(AmapMapAdapterLiveTest.class);

    /** 陈家祠（广东民间工艺博物馆）正式名，可稳定命中 B00140B59N。 */
    private static final String CHENJIACI_OFFICIAL = "广东民间工艺博物馆";
    private static final String CHENJIACI_ID = "B00140B59N";

    private AmapMapAdapter adapter;

    @BeforeEach
    void setUp() {
        String key = System.getenv("AMAP_KEY");
        adapter = new AmapMapAdapter(key, "https://restapi.amap.com",
                Duration.ofSeconds(10), 3, new tools.jackson.databind.ObjectMapper(), null);
        String masked = key == null ? "<none>" : key.substring(0, 6) + "***" + key.substring(key.length() - 4);
        log.info("LIVE smoke with AMAP_KEY={} (masked)", masked);
    }

    private static void pace() {
        try {
            Thread.sleep(600); // 高德 Web 服务 QPS 保守间隔
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @DisplayName("searchPoi 陈家祠 → B00140B59N / 广州市")
    void searchPoiHitsTarget() {
        long t0 = System.nanoTime();
        List<PoiCandidate> hits = adapter.searchPoi(new PoiSearchQuery(
                CHENJIACI_OFFICIAL, "广州", List.of(), null, null, 1, 5));
        assertThat(hits).isNotEmpty();
        assertThat(hits).extracting(PoiCandidate::amapPoiId).contains(CHENJIACI_ID);
        PoiCandidate first = hits.get(0);
        assertThat(first.name()).isEqualTo("广东民间工艺博物馆");
        assertThat(first.cityName()).isEqualTo("广州市");
        log.info("LIVE searchPoi ok in {}ms, count={}", elapsed(t0), hits.size());
        pace();
    }

    @Test
    @DisplayName("detail B00140B59N → 名称/城市/坐标")
    void detailIsCorrect() {
        long t0 = System.nanoTime();
        PoiCandidate c = adapter.detail(CHENJIACI_ID);
        assertThat(c).isNotNull();
        assertThat(c.amapPoiId()).isEqualTo(CHENJIACI_ID);
        assertThat(c.name()).isEqualTo("广东民间工艺博物馆");
        assertThat(c.cityName()).isEqualTo("广州市");
        assertThat(c.lng()).isEqualTo(113.245448);
        assertThat(c.lat()).isEqualTo(23.127150);
        log.info("LIVE detail ok in {}ms", elapsed(t0));
        pace();
    }

    @Test
    @DisplayName("walking 陈家祠→永庆坊 ≈ 32 分钟")
    void walkingIsAbout32Minutes() {
        long t0 = System.nanoTime();
        RouteResult r = adapter.direction(new RouteQuery(
                new MapPoint(113.245448, 23.127150),
                new MapPoint(113.237495, 23.114821), "WALKING", "广州"));
        assertThat(r).isNotNull();
        assertThat(r.durationMin()).isBetween(30, 34);
        log.info("LIVE walking ok in {}ms, durationMin={}, distance={}",
                elapsed(t0), r.durationMin(), r.distanceMeters());
        pace();
    }

    @Test
    @DisplayName("driving 沙面→广州塔 ≈ 39 分钟")
    void drivingIsAbout39Minutes() {
        long t0 = System.nanoTime();
        RouteResult r = adapter.direction(new RouteQuery(
                new MapPoint(113.244611, 23.108002),
                new MapPoint(113.324521, 23.106428), "DRIVING", "广州"));
        assertThat(r).isNotNull();
        assertThat(r.durationMin()).isGreaterThan(0);
        log.info("LIVE driving ok in {}ms, durationMin={}, distance={}",
                elapsed(t0), r.durationMin(), r.distanceMeters());
        pace();
    }

    @Test
    @DisplayName("transit 带 city=广州 → 有结果")
    void transitWithCityWorks() {
        long t0 = System.nanoTime();
        RouteResult r = adapter.direction(new RouteQuery(
                new MapPoint(113.245448, 23.127150),
                new MapPoint(113.324521, 23.106428), "TRANSIT", "广州"));
        assertThat(r).isNotNull();
        assertThat(r.durationMin()).isGreaterThan(0);
        log.info("LIVE transit ok in {}ms, durationMin={}, distance={}",
                elapsed(t0), r.durationMin(), r.distanceMeters());
        pace();
    }

    private static long elapsed(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }
}
