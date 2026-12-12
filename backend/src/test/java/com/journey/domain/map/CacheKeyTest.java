package com.journey.domain.map;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link CacheKey} 口径测试（3.7 §1 验收项）。
 *
 * <p>逐条验证 {@code data/cache_policy.json} 的键规范：六前缀唯一、types 顺序无关、
 * 坐标 6 位、around 不同 keyword 键不同、TRANSIT 缺 city 报错。
 */
class CacheKeyTest {

    // ---------------------------------------------------------------- 六前缀唯一

    @Test
    void onlySixPrefixesAllowed() {
        assertThat(CacheKey.PREFIXES).containsExactly(
                "search", "around", "poi", "route", "weather", "regeo");
        assertThat(CacheKey.PREFIXES).hasSize(6);
        assertThat(CacheKey.PREFIXES).doesNotHaveDuplicates();
    }

    @Test
    void everyKeyStartsWithAKnownPrefix() {
        List<String> keys = List.of(
                CacheKey.search("广州", "陈家祠", List.of("140100"), null, null),
                CacheKey.around(113.245448, 23.12715, 3000, "陈家祠", List.of("140100"), 1),
                CacheKey.poi("B00140B59N"),
                CacheKey.route("TRANSIT",
                        new MapPoint(113.245448, 23.12715),
                        new MapPoint(113.324521, 23.106428), "广州"),
                CacheKey.weather("广州", "2026-12-12"),
                CacheKey.regeo(113.245448, 23.12715));

        for (String key : keys) {
            assertThat(CacheKey.PREFIXES).contains(CacheKey.prefixOf(key));
        }
    }

    // ---------------------------------------------------------------- search

    @Test
    void searchKeyMatchesPolicyFormat() {
        String key = CacheKey.search("广州", "陈家祠", List.of("140100"), 3000, 1);

        assertThat(key).isEqualTo("search|广州|陈家祠|140100|3000|1");
    }

    @Test
    void searchKeyUsesDashForEmptyValues() {
        String key = CacheKey.search(null, "陈家祠", null, null, null);

        assertThat(key).isEqualTo("search|-|陈家祠|-|-|1");
    }

    @Test
    void searchPageDefaultsToOne() {
        assertThat(CacheKey.search("广州", "A", List.of(), null, null))
                .endsWith("|1");
        assertThat(CacheKey.search("广州", "A", List.of(), null, 3))
                .endsWith("|3");
    }

    // ---------------------------------------------------------------- types 顺序无关

    @Test
    void typesOrderDoesNotAffectKey() {
        String a = CacheKey.search("广州", "A", List.of("140100", "110205"), null, 1);
        String b = CacheKey.search("广州", "A", List.of("110205", "140100"), null, 1);

        assertThat(a).isEqualTo(b);
        assertThat(a).contains("110205,140100");
    }

    @Test
    void typesAreDeduplicated() {
        String key = CacheKey.search("广州", "A", List.of("140100", "140100", "110205"), null, 1);

        assertThat(key).contains("|110205,140100|");
    }

    // ---------------------------------------------------------------- 坐标 6 位

    @Test
    void coordinatesRoundedToSixDecimals() {
        String key = CacheKey.regeo(113.245448493892, 23.127150489);

        assertThat(key).isEqualTo("regeo|113.245448|23.127150");
    }

    @Test
    void nearByCoordinatesProduceSameKey() {
        // 6 位以下差异应被归一
        String a = CacheKey.regeo(113.2454484, 23.1271504);
        String b = CacheKey.regeo(113.2454481, 23.1271499);

        assertThat(a).isEqualTo(b);
    }

    // ---------------------------------------------------------------- around 关键词隔离

    @Test
    void aroundKeyIncludesKeyword() {
        String chenjiaci = CacheKey.around(113.245448, 23.12715, 3000, "陈家祠", List.of("140100"), 1);
        String museum = CacheKey.around(113.245448, 23.12715, 3000, "博物馆", List.of("140100"), 1);

        assertThat(chenjiaci).isNotEqualTo(museum);
        assertThat(chenjiaci).isEqualTo("around|113.245448|23.127150|3000|陈家祠|140100|1");
    }

    @Test
    void aroundAndSearchKeysAreIsolated() {
        String aroundKey = CacheKey.around(113.245448, 23.12715, 3000, "陈家祠", List.of("140100"), 1);
        String searchKey = CacheKey.search("广州", "陈家祠", List.of("140100"), 3000, 1);

        assertThat(aroundKey).startsWith("around|");
        assertThat(searchKey).startsWith("search|");
        assertThat(aroundKey).isNotEqualTo(searchKey);
    }

    @Test
    void aroundDiffersByRadius() {
        String r3000 = CacheKey.around(113.245448, 23.12715, 3000, "陈家祠", List.of(), 1);
        String r5000 = CacheKey.around(113.245448, 23.12715, 5000, "陈家祠", List.of(), 1);

        assertThat(r3000).isNotEqualTo(r5000);
    }

    // ---------------------------------------------------------------- poi

    @Test
    void poiKeyIsSimple() {
        assertThat(CacheKey.poi("B00140B59N")).isEqualTo("poi|B00140B59N");
    }

    // ---------------------------------------------------------------- route

    @Test
    void transitRouteKeyIncludesCity() {
        String key = CacheKey.route("TRANSIT",
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.324521, 23.106428), "广州");

        assertThat(key).isEqualTo(
                "route|TRANSIT|113.245448,23.127150|113.324521,23.106428|广州");
    }

    @Test
    void walkingRouteKeyHasNoCity() {
        String key = CacheKey.route("WALKING",
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.237495, 23.114821), "广州");

        assertThat(key).isEqualTo(
                "route|WALKING|113.245448,23.127150|113.237495,23.114821");
        assertThat(key).doesNotContain("广州");
    }

    @Test
    void transitWithoutCityThrows() {
        assertThatThrownBy(() -> CacheKey.route("TRANSIT",
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.324521, 23.106428), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TRANSIT");
    }

    @Test
    void transitWithoutCityViaQueryThrows() {
        RouteQuery query = new RouteQuery(
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.324521, 23.106428), "TRANSIT", null);

        assertThatThrownBy(() -> CacheKey.route(query))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void modeIsUppercased() {
        String upper = CacheKey.route("walking",
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.237495, 23.114821), null);
        String expected = CacheKey.route("WALKING",
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.237495, 23.114821), null);

        assertThat(upper).isEqualTo(expected);
    }

    @Test
    void routeRequiresCoordinates() {
        assertThatThrownBy(() -> CacheKey.route("WALKING",
                new MapPoint(null, null),
                new MapPoint(113.237495, 23.114821), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- of(query)

    @Test
    void queryWithCenterAndRadiusUsesAroundPrefix() {
        PoiSearchQuery query = new PoiSearchQuery("陈家祠", "广州", List.of("140100"),
                new MapPoint(113.245448, 23.12715), 3000, 1, 3);

        assertThat(CacheKey.of(query)).startsWith("around|");
    }

    @Test
    void queryWithoutCenterUsesSearchPrefix() {
        PoiSearchQuery query = new PoiSearchQuery("陈家祠", "广州", List.of("140100"),
                null, null, 1, 3);

        assertThat(CacheKey.of(query)).startsWith("search|");
    }

    // ---------------------------------------------------------------- weather / regeo

    @Test
    void weatherKeyFormat() {
        assertThat(CacheKey.weather("广州", "2026-12-12"))
                .isEqualTo("weather|广州|2026-12-12");
    }

    // ---------------------------------------------------------------- 关键词规范化

    @Test
    void keywordNormalizationIsCaseAndSpaceInsensitive() {
        String a = CacheKey.search("广州", "  陈 家 祠 ", List.of(), null, 1);
        String b = CacheKey.search("广州", "陈家祠", List.of(), null, 1);

        assertThat(a).isEqualTo(b);
    }
}