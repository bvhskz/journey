package com.journey.infra.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * 缓存策略：<b>直接读 {@code classpath:demo/cache_policy.json}</b>（3.7 §6 单一口径）。
 *
 * <p>这样 L1/L2 TTL 与详设口径文件同源，不存在「两套 TTL 配置」。
 *
 * <p>键规则（与 {@code CacheKey} 对应）：
 * <ul>
 *   <li>{@code search} / {@code around} / {@code poi} → 一个前缀一条策略</li>
 *   <li>{@code route} → <b>按 mode 区分</b>（WALKING 12h、DRIVING 12h、TRANSIT 6h）</li>
 * </ul>
 *
 * <p>负缓存统一 30min（本文件 {@code negative_cache_minutes}）。
 */
public final class CachePolicy {

    private static final Logger log = LoggerFactory.getLogger(CachePolicy.class);

    static final String RESOURCE = "/demo/cache_policy.json";

    /** 默认负缓存时长，文件缺失时兜底。 */
    static final long DEFAULT_NEGATIVE_MINUTES = 30;
    /** 默认 L2 TTL（小时），文件缺失时兜底（保守取最小值）。 */
    static final long DEFAULT_L2_HOURS = 6;

    /** 策略条目。 */
    public record Entry(String prefix, String mode, long l1TtlMinutes, long l2TtlHours,
                        long negativeTtlMinutes) {

        /** L1 TTL。 */
        public Duration l1Ttl() {
            return Duration.ofMinutes(Math.max(1, l1TtlMinutes));
        }

        /** L2 TTL。 */
        public Duration l2Ttl() {
            return Duration.ofHours(Math.max(1, l2TtlHours));
        }

        /** 负缓存 TTL。 */
        public Duration negativeTtl() {
            return Duration.ofMinutes(Math.max(1, negativeTtlMinutes));
        }
    }

    /** key: prefix 或 "route:MODE" → Entry。 */
    private final Map<String, Entry> byPrefix;
    private final long negativeMinutes;
    /**
     * 阶段五 5.3：负缓存 TTL 优先取配置（cache.negative-ttl-minutes），
     * 使 admin 展示值与运行时行为一致（PR #48 二次复审阻塞项 3）。
     */
    private volatile com.journey.application.ConfigService configService;

    private CachePolicy(Map<String, Entry> byPrefix, long negativeMinutes) {
        this.byPrefix = Map.copyOf(byPrefix);
        this.negativeMinutes = negativeMinutes;
    }

    public static CachePolicy load(ObjectMapper objectMapper) {
        try (InputStream in = CachePolicy.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                log.warn("Cache policy not found on classpath: {}, using conservative defaults",
                        RESOURCE);
                return empty();
            }
            JsonNode root = objectMapper.readTree(in);
            JsonNode policies = root.get("policies");
            if (policies == null || !policies.isArray()) {
                log.warn("Cache policy has no 'policies' array");
                return empty();
            }
            Map<String, Entry> map = new HashMap<>();
            for (JsonNode node : policies) {
                String prefix = text(node, "prefix");
                String mode = text(node, "mode");
                Entry entry = new Entry(
                        prefix,
                        mode,
                        longOf(node, "l1_ttl_min", 60),
                        longOf(node, "l2_ttl_hours", DEFAULT_L2_HOURS),
                        longOf(node, "negative_ttl_min", DEFAULT_NEGATIVE_MINUTES));
                String key = mode == null ? prefix : prefix + ":" + mode.toUpperCase();
                map.put(key, entry);
                // route 有多个 mode；无 mode 的条目同时登记为前缀默认
                if (mode == null) {
                    map.put(prefix, entry);
                }
            }
            long negative = longOf(root.get("_meta"), "negative_cache_minutes",
                    DEFAULT_NEGATIVE_MINUTES);
            log.info("Cache policy loaded: {} entries, negative={}min", map.size(), negative);
            return new CachePolicy(map, negative);
        } catch (IOException | JacksonException ex) {
            log.warn("Unable to load cache policy {}, using defaults", RESOURCE, ex);
            return empty();
        }
    }

    /** 空策略：全部走保守默认值。 */
    public static CachePolicy empty() {
        return new CachePolicy(Map.of(), DEFAULT_NEGATIVE_MINUTES);
    }

    /**
     * 取 L2 TTL。
     *
     * @param prefix 前缀（{@code search}/{@code around}/{@code poi}/{@code route}…）
     * @param mode   route 的交通方式；其它前缀传 null
     */
    public Duration l2Ttl(String prefix, String mode) {
        Entry entry = entry(prefix, mode);
        return entry == null ? Duration.ofHours(DEFAULT_L2_HOURS) : entry.l2Ttl();
    }

    /**
     * 取 L1 TTL。
     *
     * <p><b>L1 故意统一为 60 分钟</b>（返回 {@code l1_ttl_min}），不复用 route 的 30min：
     * L1 是进程内热缓存，只用于抵消同一任务内的重复调用；跨任务的新鲜度由 L2 的
     * per-prefix TTL（24h / 12h / 6h）保证。若把 TRANSIT 的 L1 也压到 30min，
     * 相邻两个任务就无法复用同一批路线，命中率反而下降。
     *
     * <p>因此 {@code cache_policy.json} 里的 {@code route TRANSIT l1_ttl_min=30}
     * <b>不用于 L1</b>，仅作为该模块的参考值保留。评审 P2 已确认此口径。
     */
    public Duration l1Ttl(String prefix, String mode) {
        Entry entry = entry(prefix, mode);
        if (entry == null) {
            return Duration.ofMinutes(60);
        }
        // L1 统一 60 分钟（见方法注释），不取 entry.l1Ttl()
        return Duration.ofMinutes(60);
    }

    /** 负缓存 TTL（全局统一）：配置优先，其次 cache_policy.json。 */
    public Duration negativeTtl() {
        com.journey.application.ConfigService cs = this.configService;
        if (cs != null) {
            return Duration.ofMinutes(Math.max(1, cs.negativeTtlMinutes()));
        }
        return Duration.ofMinutes(Math.max(1, negativeMinutes));
    }

    /** 由 Spring 在装配后注入；不注入时退回 cache_policy.json 的值。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setConfigService(com.journey.application.ConfigService configService) {
        this.configService = configService;
    }

    /** 取条目；route 先按 mode 精确匹配，再退前缀。 */
    public Entry entry(String prefix, String mode) {
        if (prefix == null) {
            return null;
        }
        if (mode != null) {
            Entry precise = byPrefix.get(prefix + ":" + mode.toUpperCase());
            if (precise != null) {
                return precise;
            }
        }
        return byPrefix.get(prefix);
    }

    // ---------------------------------------------------------------- 解析工具

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asString(null);
    }

    private static long longOf(JsonNode node, String field, long fallback) {
        if (node == null) {
            return fallback;
        }
        JsonNode v = node.get(field);
        if (v == null || v.isNull() || !v.isNumber()) {
            return fallback;
        }
        return v.asLong();
    }
}