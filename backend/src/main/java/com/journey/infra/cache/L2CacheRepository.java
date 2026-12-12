package com.journey.infra.cache;

import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.RouteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * L2 共享缓存（MySQL，3.7 §2）。
 *
 * <p>表映射：
 * <ul>
 *   <li>{@code search|} / {@code around|} → {@code poi_search_cache}，结果整体存 {@code raw_json}，
 *       {@code missing=1} 表示负缓存</li>
 *   <li>{@code poi|} → {@code poi_cache}，{@code payload_json} 存 {@link PoiCandidate}，
 *       {@code missing=1} 表示 POI 确实不存在</li>
 *   <li>{@code route|} → {@code route_cache}，{@code duration_min}/{@code distance_m} 单独存列
 *       （R2.1 要快读，不解析 JSON），{@code missing=1} 表示确实无可用路线</li>
 * </ul>
 *
 * <p><b>过期即视为未命中</b>；过期行懒删除，不阻塞读。
 *
 * <p><b>负缓存与失败严格区分</b>：本类只提供读写能力，
 * 「外部失败不写缓存」由调用方（装饰器）保证。
 */
@Component
public class L2CacheRepository {

    private static final Logger log = LoggerFactory.getLogger(L2CacheRepository.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public L2CacheRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    // ---------------------------------------------------------------- 读

    /** 读 POI 检索结果；未命中或已过期返回 {@code null}。 */
    public List<PoiCandidate> search(String cacheKey) {
        List<Row> rows = jdbc.query(
                "SELECT raw_json, missing FROM poi_search_cache "
                        + "WHERE cache_key = ? AND expires_at > ?",
                (rs, i) -> new Row(rs.getString("raw_json"), rs.getBoolean("missing")),
                cacheKey, LocalDateTime.now());
        if (rows.isEmpty()) {
            return null;
        }
        Row row = rows.get(0);
        if (row.missing()) {
            return List.of();
        }
        List<PoiCandidate> parsed = readCandidates(row.payload());
        return parsed == null ? null : parsed;
    }

    /**
     * 读 POI 详情；未命中/过期返回 {@link PoiDetailHit#miss()}。
     *
     * <p>{@code poi_cache} 的主键是 {@code amap_poi_id}（不是 {@code cache_key}），
     * 故这里按 POI ID 查，不传带前缀的缓存键。
     */
    public PoiDetailHit poi(String amapPoiId) {
        List<Row> rows = jdbc.query(
                "SELECT payload_json, missing FROM poi_cache "
                        + "WHERE amap_poi_id = ? AND expires_at > ?",
                (rs, i) -> new Row(rs.getString("payload_json"), rs.getBoolean("missing")),
                amapPoiId, LocalDateTime.now());
        if (rows.isEmpty()) {
            return PoiDetailHit.miss();
        }
        Row row = rows.get(0);
        if (row.missing()) {
            return PoiDetailHit.negativeHit();
        }
        PoiCandidate candidate = readCandidate(row.payload());
        return candidate == null ? PoiDetailHit.miss() : PoiDetailHit.hit(candidate);
    }

    /** 读路径；未命中/过期返回 {@code null}，负缓存返回 {@link RouteHit#negativeHit()}。 */
    public RouteHit route(String cacheKey) {
        List<Row2> rows = jdbc.query(
                "SELECT duration_min, distance_m, missing FROM route_cache "
                        + "WHERE cache_key = ? AND expires_at > ?",
                (rs, i) -> new Row2(
                        rs.getObject("duration_min") == null ? null : rs.getInt("duration_min"),
                        rs.getObject("distance_m") == null ? null : rs.getInt("distance_m"),
                        rs.getBoolean("missing")),
                cacheKey, LocalDateTime.now());
        if (rows.isEmpty()) {
            return RouteHit.miss();
        }
        Row2 row = rows.get(0);
        if (row.missing() || row.durationMin() == null) {
            return RouteHit.negativeHit();
        }
        return RouteHit.hit(new RouteResult(row.durationMin(),
                row.distanceMeters() == null ? 0 : row.distanceMeters()));
    }

    // ---------------------------------------------------------------- 写

    /**
     * 写 POI 检索结果。
     *
     * @param results 空列表表示负缓存
     */
    public void putSearch(String cacheKey, String city, String keyword, String types,
                          Integer radiusMeters, Double centerLng, Double centerLat,
                          List<PoiCandidate> results, LocalDateTime expiresAt) {
        boolean missing = results == null || results.isEmpty();
        String json = missing ? null : writeCandidates(results);
        jdbc.update(
                "INSERT INTO poi_search_cache "
                        + "(cache_key, city, keyword, types, radius_m, center_lng, center_lat, "
                        + " raw_json, missing, source, fetched_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'amap', ?, ?) "
                        + "ON DUPLICATE KEY UPDATE city = VALUES(city), "
                        + "keyword = VALUES(keyword), types = VALUES(types), "
                        + "radius_m = VALUES(radius_m), "
                        + "center_lng = VALUES(center_lng), center_lat = VALUES(center_lat), "
                        + "raw_json = VALUES(raw_json), "
                        + "missing = VALUES(missing), fetched_at = VALUES(fetched_at), "
                        + "expires_at = VALUES(expires_at)",
                cacheKey,
                city == null || city.isBlank() ? "-" : city,
                keyword == null ? "-" : keyword,
                types,
                radiusMeters,
                centerLng,
                centerLat,
                json,
                missing,
                LocalDateTime.now(),
                expiresAt);
    }

    /** 写 POI 详情；{@code candidate} 为 null 表示负缓存。 */
    public void putPoi(String amapPoiId, PoiCandidate candidate, LocalDateTime expiresAt) {
        boolean missing = candidate == null;
        jdbc.update(
                "INSERT INTO poi_cache "
                        + "(amap_poi_id, name, city, lng, lat, typecode, type, "
                        + " payload_json, missing, source, fetched_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'amap', ?, ?) "
                        + "ON DUPLICATE KEY UPDATE name = VALUES(name), "
                        + "city = VALUES(city), lng = VALUES(lng), lat = VALUES(lat), "
                        + "typecode = VALUES(typecode), type = VALUES(type), "
                        + "payload_json = VALUES(payload_json), "
                        + "missing = VALUES(missing), fetched_at = VALUES(fetched_at), "
                        + "expires_at = VALUES(expires_at)",
                amapPoiId,
                candidate == null ? "-" : candidate.name(),
                candidate == null || candidate.cityName() == null ? "-" : candidate.cityName(),
                candidate == null || candidate.lng() == null ? 0.0 : candidate.lng(),
                candidate == null || candidate.lat() == null ? 0.0 : candidate.lat(),
                candidate == null ? null : candidate.typecode(),
                candidate == null ? null : candidate.type(),
                missing ? null : writeCandidate(candidate),
                missing,
                LocalDateTime.now(),
                expiresAt);
    }

    /** 写路径；{@code result} 为 null 表示负缓存。 */
    public void putRoute(String cacheKey, String mode, String origin, String destination,
                         String city, RouteResult result, LocalDateTime expiresAt) {
        boolean missing = result == null;
        jdbc.update(
                "INSERT INTO route_cache "
                        + "(cache_key, mode, origin, destination, city, duration_min, distance_m, "
                        + " missing, source, fetched_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'amap', ?, ?) "
                        + "ON DUPLICATE KEY UPDATE duration_min = VALUES(duration_min), "
                        + "distance_m = VALUES(distance_m), missing = VALUES(missing), "
                        + "fetched_at = VALUES(fetched_at), expires_at = VALUES(expires_at)",
                cacheKey,
                mode,
                origin,
                destination,
                city,
                missing ? null : result.durationMin(),
                missing ? null : result.distanceMeters(),
                missing,
                LocalDateTime.now(),
                expiresAt);
    }

    // ---------------------------------------------------------------- 清理

    /** 懒删除过期行；由定时任务或手动调用，失败不影响主流程。 */
    public int purgeExpired() {
        LocalDateTime now = LocalDateTime.now();
        int removed = 0;
        removed += safeDelete("DELETE FROM poi_search_cache WHERE expires_at <= ?", now);
        removed += safeDelete("DELETE FROM poi_cache WHERE expires_at <= ?", now);
        removed += safeDelete("DELETE FROM route_cache WHERE expires_at <= ?", now);
        return removed;
    }

    private int safeDelete(String sql, LocalDateTime now) {
        try {
            return jdbc.update(sql, now);
        } catch (RuntimeException ex) {
            log.warn("Purge expired cache failed: {}", ex.getClass().getSimpleName());
            return 0;
        }
    }

    // ---------------------------------------------------------------- 序列化

    private String writeCandidate(PoiCandidate candidate) {
        try {
            return objectMapper.writeValueAsString(candidate);
        } catch (JacksonException ex) {
            log.warn("Serialize PoiCandidate failed");
            return null;
        }
    }

    private String writeCandidates(List<PoiCandidate> candidates) {
        try {
            return objectMapper.writeValueAsString(candidates);
        } catch (JacksonException ex) {
            log.warn("Serialize PoiCandidate list failed");
            return null;
        }
    }

    private PoiCandidate readCandidate(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, PoiCandidate.class);
        } catch (JacksonException ex) {
            log.warn("Deserialize PoiCandidate failed");
            return null;
        }
    }

    private List<PoiCandidate> readCandidates(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, PoiCandidate.class));
        } catch (JacksonException ex) {
            log.warn("Deserialize PoiCandidate list failed");
            return null;
        }
    }

    // ---------------------------------------------------------------- 共享序列化（L1 复用）

    /** 序列化单个 POI；失败返回 null（调用方跳过缓存）。 */
    static String serializeCandidate(PoiCandidate candidate) {
        return SHARED.write(candidate);
    }

    /** 序列化 POI 列表。 */
    static String serializeCandidates(List<PoiCandidate> candidates) {
        return SHARED.write(candidates);
    }

    /** 反序列化单个 POI；失败返回 null。 */
    static PoiCandidate deserializeCandidate(String json) {
        return SHARED.readOne(json);
    }

    /** 反序列化 POI 列表；失败返回 null。 */
    static List<PoiCandidate> deserializeCandidates(String json) {
        return SHARED.readList(json);
    }

    /** 序列化路径结果。 */
    static String serializeRoute(RouteResult result) {
        return SHARED.write(result);
    }

    /** 反序列化路径结果。 */
    static RouteResult deserializeRoute(String json) {
        return SHARED.readRoute(json);
    }

    /**
     * L1/L2 共用的序列化器（无状态，静态持有）。
     *
     * <p>单独抽出来是为了让 {@code L1Cache} 不依赖 Spring 注入的 ObjectMapper，
     * 同时保证两层对同一对象的 JSON 表示完全一致。
     */
    private static final Serializer SHARED = new Serializer();

    private static final class Serializer {

        private final ObjectMapper mapper = new ObjectMapper();

        String write(Object value) {
            try {
                return mapper.writeValueAsString(value);
            } catch (JacksonException ex) {
                log.warn("Serialize failed: {}", value == null ? "null" : value.getClass().getSimpleName());
                return null;
            }
        }

        PoiCandidate readOne(String json) {
            if (json == null || json.isBlank()) {
                return null;
            }
            try {
                return mapper.readValue(json, PoiCandidate.class);
            } catch (JacksonException ex) {
                log.warn("Deserialize PoiCandidate failed");
                return null;
            }
        }

        List<PoiCandidate> readList(String json) {
            if (json == null || json.isBlank()) {
                return null;
            }
            try {
                return mapper.readValue(json,
                        mapper.getTypeFactory().constructCollectionType(List.class, PoiCandidate.class));
            } catch (JacksonException ex) {
                log.warn("Deserialize PoiCandidate list failed");
                return null;
            }
        }

        RouteResult readRoute(String json) {
            if (json == null || json.isBlank()) {
                return null;
            }
            try {
                return mapper.readValue(json, RouteResult.class);
            } catch (JacksonException ex) {
                log.warn("Deserialize RouteResult failed");
                return null;
            }
        }
    }
    // ---------------------------------------------------------------- 结果类型

    private record Row(String payload, boolean missing) {
    }

    private record Row2(Integer durationMin, Integer distanceMeters, boolean missing) {
    }

    /** POI 详情查找结果：区分「命中」「负缓存命中」「未命中」三态。 */
    public record PoiDetailHit(PoiCandidate candidate, boolean negative, boolean found) {

        public static PoiDetailHit hit(PoiCandidate candidate) {
            return new PoiDetailHit(candidate, false, true);
        }

        public static PoiDetailHit negativeHit() {
            return new PoiDetailHit(null, true, true);
        }

        public static PoiDetailHit miss() {
            return new PoiDetailHit(null, false, false);
        }
    }

    /** 路径查找结果：区分三态。 */
    public record RouteHit(RouteResult result, boolean negative, boolean found) {

        public static RouteHit hit(RouteResult result) {
            return new RouteHit(result, false, true);
        }

        public static RouteHit negativeHit() {
            return new RouteHit(null, true, true);
        }

        public static RouteHit miss() {
            return new RouteHit(null, false, false);
        }
    }
}