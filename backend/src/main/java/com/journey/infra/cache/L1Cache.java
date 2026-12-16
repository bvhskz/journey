package com.journey.infra.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.journey.application.CacheProperties;
import com.journey.application.ConfigService;
import com.journey.domain.map.PoiCandidate;
import com.journey.domain.map.RouteResult;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * L1 进程内缓存（Caffeine，3.7 §2）。
 *
 * <p><b>只存「成功结果 + 负缓存」</b>，不存异常；容器用 {@link Entry} 统一表达，
 * 便于装饰器区分「命中的空结果」与「未命中」。
 *
 * <p>TTL 取 {@code cache.l1-ttl-minutes}（默认 60，对应 cache_policy 的 l1_ttl_min）；
 * 容量取 {@code cache.l1-max-size}（默认 2000 条，热 Key 场景足够）。
 *
 * <p>注意：L1 只有进程内可见，多实例部署时各自独立；跨实例一致性由 L2 保证。
 */
@Component
public class L1Cache {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(L1Cache.class);

    /**
     * 一个缓存条目：{@code payload} 为空表示负缓存命中。
     *
     * <p>注意 record 会自动生成 {@code negative()} 访问器，
     * 因此静态工厂命名为 {@code ofNegative()}，避免同名冲突。
     */
    public record Entry(String payload, boolean negative) {

        public static Entry of(String payload) {
            return new Entry(payload, false);
        }

        public static Entry ofNegative() {
            return new Entry(null, true);
        }
    }

    /**
     * 阶段五 5.3：{@code cache.*} 必须真正生效（PR #48 评审阻塞项 1）。
     *
     * <p>Caffeine 的 TTL/容量<b>在构建时固定、不能改</b>。所以不做「运行时刷 TTL」，
     * 而是记住构建时用的值：一旦 {@link ConfigService} 的快照里 TTL/容量变了，
     * 就<b>整体重建</b>缓存实例。缓存是纯性能组件，重建只丢命中率、不影响正确性。
     *
     * <p>{@code configService} 为 null（老单测/切片）时退回 {@link CacheProperties}。
     */
    private final ConfigService configService;
    /** 兜底来源：configService 为 null 时用它的值。 */
    private final CacheProperties properties;

    private volatile Cache<String, Entry> current;
    private volatile int builtTtlMinutes;
    private volatile int builtMaxSize;

    public L1Cache(CacheProperties properties) {
        this(properties, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public L1Cache(CacheProperties properties, ConfigService configService) {
        this.configService = configService;
        this.properties = properties;
        this.builtTtlMinutes = ttlFrom(properties);
        this.builtMaxSize = sizeFrom(properties);
        this.current = build(builtTtlMinutes, builtMaxSize);
    }

    private int ttlFrom(CacheProperties properties) {
        if (configService != null) {
            return Math.max(1, configService.l1TtlMinutes());
        }
        return (int) Math.max(1L, properties.getL1TtlMinutes());
    }

    private int sizeFrom(CacheProperties properties) {
        if (configService != null) {
            return Math.max(16, configService.l1MaxSize());
        }
        return (int) Math.max(16L, properties.getL1MaxSize());
    }

    private static Cache<String, Entry> build(int ttlMinutes, int maxSize) {
        return Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofMinutes(ttlMinutes))
                .maximumSize(maxSize)
                .build();
    }

    /**
     * 取当前缓存实例；配置里的 TTL/容量变了就重建。
     *
     * <p>每次读写都会调用一次——只是一次 volatile 读与两次 int 比较，开销可忽略。
     */
    private Cache<String, Entry> live() {
        if (configService == null) {
            return current;
        }
        int ttl = ttlFrom(properties);
        int size = sizeFrom(properties);
        if (ttl != builtTtlMinutes || size != builtMaxSize) {
            synchronized (this) {
                if (ttl != builtTtlMinutes || size != builtMaxSize) {
                    log.info("L1 cache rebuilt: ttl {}->{} min, size {}->{}",
                            builtTtlMinutes, ttl, builtMaxSize, size);
                    this.builtTtlMinutes = ttl;
                    this.builtMaxSize = size;
                    this.current = build(ttl, size);
                }
            }
        }
        return current;
    }

    // ---------------------------------------------------------------- 检索结果

    /** 读检索结果；null 表示未命中，空列表表示负缓存命中。 */
    public List<PoiCandidate> getSearch(String key) {
        Entry entry = live().getIfPresent(key);
        if (entry == null) {
            return null;
        }
        if (entry.negative()) {
            return List.of();
        }
        return L2CacheRepository.deserializeCandidates(entry.payload());
    }

    /** 写检索结果；空列表写负缓存。 */
    public void putSearch(String key, List<PoiCandidate> results) {
        if (results == null || results.isEmpty()) {
            live().put(key, Entry.ofNegative());
            return;
        }
        String json = L2CacheRepository.serializeCandidates(results);
        if (json != null) {
            live().put(key, Entry.of(json));
        }
    }

    // ---------------------------------------------------------------- POI 详情

    /** 读 POI 详情；三态区分。 */
    public DetailHit getPoi(String key) {
        Entry entry = live().getIfPresent(key);
        if (entry == null) {
            return DetailHit.miss();
        }
        if (entry.negative()) {
            return DetailHit.negativeHit();
        }
        PoiCandidate candidate = L2CacheRepository.deserializeCandidate(entry.payload());
        return candidate == null ? DetailHit.miss() : DetailHit.hit(candidate);
    }

    public void putPoi(String key, PoiCandidate candidate) {
        if (candidate == null) {
            live().put(key, Entry.ofNegative());
            return;
        }
        String json = L2CacheRepository.serializeCandidate(candidate);
        if (json != null) {
            live().put(key, Entry.of(json));
        }
    }

    // ---------------------------------------------------------------- 路径

    public RouteHit getRoute(String key) {
        Entry entry = live().getIfPresent(key);
        if (entry == null) {
            return RouteHit.miss();
        }
        if (entry.negative()) {
            return RouteHit.negativeHit();
        }
        RouteResult result = L2CacheRepository.deserializeRoute(entry.payload());
        return result == null ? RouteHit.miss() : RouteHit.hit(result);
    }

    public void putRoute(String key, RouteResult result) {
        if (result == null) {
            live().put(key, Entry.ofNegative());
            return;
        }
        String json = L2CacheRepository.serializeRoute(result);
        if (json != null) {
            live().put(key, Entry.of(json));
        }
    }

    // ---------------------------------------------------------------- 维护

    /** 清空（单测与排障用）。 */
    public void clear() {
        live().invalidateAll();
    }

    /** 当前条目数（测试断言用）。 */
    public long size() {
        return live().estimatedSize();
    }

    // ---------------------------------------------------------------- 结果类型

    public record DetailHit(PoiCandidate candidate, boolean negative, boolean found) {

        public static DetailHit hit(PoiCandidate candidate) {
            return new DetailHit(candidate, false, true);
        }

        public static DetailHit negativeHit() {
            return new DetailHit(null, true, true);
        }

        public static DetailHit miss() {
            return new DetailHit(null, false, false);
        }
    }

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