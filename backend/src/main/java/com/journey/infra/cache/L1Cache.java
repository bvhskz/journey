package com.journey.infra.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.journey.application.CacheProperties;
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

    private final Cache<String, Entry> store;

    public L1Cache(CacheProperties properties) {
        Duration ttl = Duration.ofMinutes(Math.max(1, properties.getL1TtlMinutes()));
        this.store = Caffeine.newBuilder()
                .expireAfterWrite(ttl)
                .maximumSize(Math.max(16, properties.getL1MaxSize()))
                .build();
    }

    // ---------------------------------------------------------------- 检索结果

    /** 读检索结果；null 表示未命中，空列表表示负缓存命中。 */
    public List<PoiCandidate> getSearch(String key) {
        Entry entry = store.getIfPresent(key);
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
            store.put(key, Entry.ofNegative());
            return;
        }
        String json = L2CacheRepository.serializeCandidates(results);
        if (json != null) {
            store.put(key, Entry.of(json));
        }
    }

    // ---------------------------------------------------------------- POI 详情

    /** 读 POI 详情；三态区分。 */
    public DetailHit getPoi(String key) {
        Entry entry = store.getIfPresent(key);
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
            store.put(key, Entry.ofNegative());
            return;
        }
        String json = L2CacheRepository.serializeCandidate(candidate);
        if (json != null) {
            store.put(key, Entry.of(json));
        }
    }

    // ---------------------------------------------------------------- 路径

    public RouteHit getRoute(String key) {
        Entry entry = store.getIfPresent(key);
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
            store.put(key, Entry.ofNegative());
            return;
        }
        String json = L2CacheRepository.serializeRoute(result);
        if (json != null) {
            store.put(key, Entry.of(json));
        }
    }

    // ---------------------------------------------------------------- 维护

    /** 清空（单测与排障用）。 */
    public void clear() {
        store.invalidateAll();
    }

    /** 当前条目数（测试断言用）。 */
    public long size() {
        return store.estimatedSize();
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