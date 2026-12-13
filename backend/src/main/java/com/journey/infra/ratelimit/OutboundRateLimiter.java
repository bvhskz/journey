package com.journey.infra.ratelimit;

import com.journey.application.RateLimitProperties;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 出站限流（3.7 §3，评审 P1-3 修正版）。
 *
 * <p><b>POI 与 route 共用高德服务组配额</b>，因此只有一个桶。
 *
 * <p><b>严格不失突发</b>：令牌桶的 {@code capacity = rate} 会让启动瞬间一次放行
 * {@code rate} 个令牌，随后按速率补充，导致<b>滚动 1 秒内可能超过 rate 次</b>
 * （评审实测：清空 L2 冷启动 4 次 RATE_LIMITED）。高德按实际 QPS 判定，故改用
 * <b>最小间隔</b>方案：两次放行之间至少间隔 {@code 1/rate} 秒（3QPS → 334ms），
 * 任意滚动 1 秒窗口内调用次数恒 ≤ rate。
 *
 * <p>等待超过 {@code rate-limit.acquire-timeout-millis} 才抛
 * {@link MapServiceException}(RATE_LIMITED)，由规则记 unknown。
 */
@Component
public class OutboundRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(OutboundRateLimiter.class);

    private final RateLimitProperties properties;

    /** 上一次放行的时刻（纳秒）。0 表示尚未放行过。 */
    private long lastPermitNanos = 0L;

    /** 两次放行之间的最小间隔（纳秒）。 */
    private final long minIntervalNanos;

    public OutboundRateLimiter(RateLimitProperties properties) {
        this.properties = properties;
        double qps = Math.max(0.1, properties.getSharedQps());
        this.minIntervalNanos = (long) (1_000_000_000L / qps);
        log.info("Outbound rate limiter ready (shared, strict): {} QPS for POI+route, "
                        + "min interval {}ms",
                qps, minIntervalNanos / 1_000_000);
    }

    /** 取 POI 检索令牌（共享配额）；超时抛 RATE_LIMITED。 */
    public void acquirePoi() {
        acquire("poi");
    }

    /** 取路径规划令牌（共享配额）；超时抛 RATE_LIMITED。 */
    public void acquireRoute() {
        acquire("route");
    }

    /**
     * 取一个令牌：保证与上次放行的间隔 ≥ {@code 1/QPS}。
     *
     * <p>用 {@code synchronized} 串行化，多线程下不会同时越过间隔检查。
     */
    private synchronized void acquire(String name) {
        long timeoutNanos = properties.getAcquireTimeoutMillis() * 1_000_000L;
        long deadline = System.nanoTime() + timeoutNanos;

        while (true) {
            long now = System.nanoTime();
            long earliest = lastPermitNanos + minIntervalNanos;
            if (lastPermitNanos == 0L || now >= earliest) {
                lastPermitNanos = now;
                return;
            }
            long waitNanos = earliest - now;
            if (System.nanoTime() + waitNanos > deadline) {
                log.warn("Outbound rate limit exceeded for {}: wait {}ms > timeout",
                        name, waitNanos / 1_000_000);
                throw new MapServiceException(UnknownReason.RATE_LIMITED,
                        "出站限流：" + name + " 等待令牌超时");
            }
            try {
                Thread.sleep(Math.max(1, waitNanos / 1_000_000));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MapServiceException(UnknownReason.RATE_LIMITED,
                        "出站限流：" + name + " 等待被中断", ex);
            }
        }
    }

    /** 仅供测试：重置放行状态。 */
    synchronized void resetForTest() {
        lastPermitNanos = 0L;
    }
}