package com.journey.infra.ratelimit;

import com.journey.application.RateLimitProperties;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 出站令牌桶（3.7 §3）。
 *
 * <p>POI 与 route 各一个桶，默认 3 QPS（{@code data/cache_policy.json} 的
 * {@code qps_per_service}）。
 *
 * <p><b>等待而非直接拒绝</b>：任务书建议「等待令牌，保证 47 次调用在 P95 18s 内」。
 * 等待超过 {@code rate-limit.acquire-timeout-millis} 才抛
 * {@link MapServiceException}(RATE_LIMITED)，由规则记 unknown。
 *
 * <p><b>注意</b>：本类只做「出站」限流；入站 IP/全局限流在
 * {@code InboundRateLimitFilter}。
 */
@Component
public class OutboundRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(OutboundRateLimiter.class);

    /**
     * <b>共享令牌桶</b>：POI 与 route 共用。
     *
     * <p>原因：高德 Key 的服务组配额是共享的，之前分成两个 3QPS 桶会让实际并发
     * 打到 6QPS，真实冒烟已复现 RATE_LIMITED（评审 P1-3）。
     */
    private final TokenBucket amapBucket;
    private final RateLimitProperties properties;

    public OutboundRateLimiter(RateLimitProperties properties) {
        this.properties = properties;
        // 容量取 1 秒的量，允许 1 秒突发
        this.amapBucket = new TokenBucket(properties.getSharedQps());
        log.info("Outbound rate limiter ready (shared): {} QPS for POI+route, "
                        + "per-service observation poi={} route={}",
                properties.getSharedQps(), properties.getPoiQps(), properties.getRouteQps());
    }

    /** 取 POI 检索令牌（共享桶）；超时抛 RATE_LIMITED。 */
    public void acquirePoi() {
        acquire(amapBucket, "poi");
    }

    /** 取路径规划令牌（共享桶）；超时抛 RATE_LIMITED。 */
    public void acquireRoute() {
        acquire(amapBucket, "route");
    }

    private void acquire(TokenBucket bucket, String name) {
        if (bucket.tryAcquire(properties.getAcquireTimeoutMillis())) {
            return;
        }
        log.warn("Outbound rate limit exceeded for {}", name);
        throw new MapServiceException(UnknownReason.RATE_LIMITED,
                "出站限流：" + name + " 等待令牌超时");
    }

    /** 仅供测试：重置桶内令牌。 */
    void resetForTest() {
        amapBucket.reset();
    }

    /**
     * 简单令牌桶：按速率补充，最多累积 1 秒的量（限制突发）。
     *
     * <p>用 synchronized + 时间戳计算，不引入额外依赖；3QPS 场景下开销可忽略。
     */
    static final class TokenBucket {

        private final double ratePerSecond;
        private final double capacity;
        private double tokens;
        private long lastRefillNanos;

        TokenBucket(double ratePerSecond) {
            this.ratePerSecond = Math.max(0.1, ratePerSecond);
            this.capacity = Math.max(1, ratePerSecond);
            this.tokens = this.capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        /**
         * 尝试取 1 个令牌，最多等待 {@code timeoutMillis}。
         *
         * @return 取到返回 true；超时返回 false
         */
        synchronized boolean tryAcquire(long timeoutMillis) {
            long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
            while (true) {
                refill();
                if (tokens >= 1.0) {
                    tokens -= 1.0;
                    return true;
                }
                double needSeconds = (1.0 - tokens) / ratePerSecond;
                long sleepMillis = (long) Math.ceil(needSeconds * 1000);
                if (System.nanoTime() + sleepMillis * 1_000_000L > deadline) {
                    return false;
                }
                try {
                    Thread.sleep(Math.max(1, sleepMillis));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }

        private void refill() {
            long now = System.nanoTime();
            double elapsedSeconds = (now - lastRefillNanos) / 1_000_000_000.0;
            if (elapsedSeconds <= 0) {
                return;
            }
            tokens = Math.min(capacity, tokens + elapsedSeconds * ratePerSecond);
            lastRefillNanos = now;
        }

        synchronized void reset() {
            tokens = capacity;
            lastRefillNanos = System.nanoTime();
        }
    }
}