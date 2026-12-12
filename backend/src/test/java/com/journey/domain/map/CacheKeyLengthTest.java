package com.journey.domain.map;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 评审 P2-5 验收：缓存键长度保护（{@code poi_search_cache.cache_key VARCHAR(128)}）。
 *
 * <p>长关键词 + 多类型 + 城市可能把键推到 200+ 字符，直接写库会 SQL 报错。
 */
class CacheKeyLengthTest {

    @Test
    void normalKeyIsNotShortened() {
        String key = CacheKey.search("广州", "陈家祠", List.of("140100"), 3000, 1);
        assertThat(key).doesNotContain("#");
        assertThat(key.length()).isLessThanOrEqualTo(CacheKey.MAX_KEY_LENGTH);
    }

    @Test
    void veryLongKeyIsShortenedUnderLimit() {
        String hugeCity = "广".repeat(60);
        String hugeKeyword = "很长的关键词".repeat(30);   // 180 字符
        String key = CacheKey.search(hugeCity, hugeKeyword,
                List.of("140100", "140200", "140300", "140400"), 9999, 99);

        assertThat(key.length())
                .as("必须收敛到数据库列长度内")
                .isLessThanOrEqualTo(CacheKey.MAX_KEY_LENGTH);
        assertThat(key).contains("#");
    }

    @Test
    void shortenedKeyKeepsPrefixForReadability() {
        String key = CacheKey.search("广州", "关键词".repeat(60), List.of(), 3000, 1);
        assertThat(key).startsWith("search|");
    }

    @Test
    void differentLongKeysProduceDifferentShortenedKeys() {
        String a = CacheKey.search("广州", "甲".repeat(200), List.of(), 3000, 1);
        String b = CacheKey.search("广州", "乙".repeat(200), List.of(), 3000, 1);

        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void shorteningIsDeterministic() {
        String a = CacheKey.search("广州", "关键词".repeat(60), List.of(), 3000, 1);
        String b = CacheKey.search("广州", "关键词".repeat(60), List.of(), 3000, 1);
        assertThat(a).isEqualTo(b);
    }

    @Test
    void longRouteKeyIsShortened() {
        String city = "广".repeat(80);
        String key = CacheKey.route("TRANSIT",
                new MapPoint(113.245448, 23.12715),
                new MapPoint(113.324521, 23.106428), city);

        assertThat(key.length()).isLessThanOrEqualTo(CacheKey.MAX_KEY_LENGTH);
    }
}