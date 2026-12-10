package com.journey.application;

import com.journey.domain.validation.model.PlanItem;
import com.journey.domain.validation.model.TripInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通勤 fixture：B 的 2.6 {@code data/commute_fixture.json}（打包到 {@code classpath:demo/}）。
 *
 * <p>键为 {@code amapPoiId}（缺失时退 {@code name:<POI名称>}）；首项起点为 {@code ORIGIN}。
 *
 * <p><b>缺失 leg 返回 {@code null}</b>（路径失败），<b>禁止默认通勤</b>——
 * 与任务书 §2 口径一致。fixture 不可用时退化为直线距离估算。
 */
public final class CommuteFixture {

    private static final Logger log = LoggerFactory.getLogger(CommuteFixture.class);

    static final String RESOURCE = "/demo/commute_fixture.json";
    static final String ORIGIN_KEY = "ORIGIN";
    static final String NAME_PREFIX = "name:";

    /** 直线估算速度（km/h），仅在没有 fixture 时使用。 */
    static final double FALLBACK_SPEED_KMH = 25.0;
    static final int FALLBACK_MIN = 5;

    /** key: "FROM>TO" → 分钟。 */
    private final Map<String, Integer> legs;
    /** key: POI 主键（amapPoiId 或 name:名称）→ 分钟，用于 ORIGIN 首项。 */
    private final boolean available;

    private CommuteFixture(Map<String, Integer> legs, boolean available) {
        this.legs = Map.copyOf(legs);
        this.available = available;
    }

    public static CommuteFixture empty() {
        return new CommuteFixture(Map.of(), false);
    }

    /** 从 classpath 加载；文件缺失或损坏时返回 {@link #empty()} 并记 WARN。 */
    public static CommuteFixture load(ObjectMapper objectMapper) {
        try (InputStream in = CommuteFixture.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("Commute fixture not found on classpath: {}, falling back to straight-line",
                        RESOURCE);
                return empty();
            }
            JsonNode root = objectMapper.readTree(in);
            JsonNode legsNode = root.get("legs");
            if (legsNode == null || !legsNode.isArray()) {
                log.warn("Commute fixture has no 'legs' array: {}", RESOURCE);
                return empty();
            }
            Map<String, Integer> legs = new HashMap<>();
            for (JsonNode leg : legsNode) {
                String from = text(leg.get("from"));
                String to = text(leg.get("to"));
                Integer minutes = intOrNull(leg.get("minutes"));
                if (from == null || to == null || minutes == null) {
                    continue;
                }
                legs.put(from + ">" + to, minutes);
            }
            log.info("Commute fixture loaded: {} legs", legs.size());
            return new CommuteFixture(legs, true);
        } catch (IOException | JacksonException ex) {
            log.warn("Unable to load commute fixture {}, falling back to straight-line", RESOURCE, ex);
            return empty();
        }
    }

    /** 供单测构造。 */
    static CommuteFixture of(Map<String, Integer> legs) {
        return new CommuteFixture(legs, true);
    }

    /**
     * 查一段通勤分钟。
     *
     * @return 分钟；fixture 缺该 leg 或不可用时返回 {@code null}（路径失败），不默认 0
     */
    public Integer minutes(TripInput trip, PlanItem previous, PlanItem current) {
        if (current == null) {
            return null;
        }
        if (previous == null) {
            // 首项：必须有出发地，否则无从计算——不能用 fixture 的 ORIGIN 兜底，
            // 否则「缺 origin」场景会算出通勤、R2.3 误判为 PASS（任务书 §2：缺失 leg → null）。
            if (trip == null || trip.origin() == null) {
                return null;
            }
        }
        String fromKey = previous == null ? ORIGIN_KEY : keyOf(previous);
        String toKey = keyOf(current);
        if (fromKey == null || toKey == null) {
            return null;
        }
        if (available) {
            Integer minutes = legs.get(fromKey + ">" + toKey);
            if (minutes == null) {
                log.debug("Commute leg not found: {} -> {} (treated as path failure)", fromKey, toKey);
            }
            return minutes;
        }
        // fixture 不可用：退化为直线估算
        return straightLine(trip, previous, current);
    }

    /** POI 键：优先 amapPoiId，缺失退 {@code name:规范化名称}。 */
    private static String keyOf(PlanItem item) {
        return item == null ? null : PoiKeys.keyOf(item.amapPoiId(), item.poiName());
    }

    private static Integer straightLine(TripInput trip, PlanItem previous, PlanItem current) {
        double fromLng;
        double fromLat;
        if (previous == null) {
            if (trip == null || trip.origin() == null
                    || trip.origin().lng() == null || trip.origin().lat() == null) {
                return null;
            }
            fromLng = trip.origin().lng();
            fromLat = trip.origin().lat();
        } else {
            if (previous.lng() == null || previous.lat() == null) {
                return null;
            }
            fromLng = previous.lng();
            fromLat = previous.lat();
        }
        if (current.lng() == null || current.lat() == null) {
            return null;
        }
        double km = com.journey.domain.validation.util.GeoUtil
                .haversine(fromLng, fromLat, current.lng(), current.lat()) / 1000.0;
        return Math.max(FALLBACK_MIN, (int) Math.round(km / FALLBACK_SPEED_KMH * 60));
    }

    private static String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asString(null);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Integer intOrNull(JsonNode node) {
        return node == null || node.isNull() ? null : node.asInt();
    }

    @SuppressWarnings("unused")
    private static final TypeReference<List<Map<String, Object>>> UNUSED = new TypeReference<>() {
    };
}