package com.journey.infra.ratelimit;

import com.journey.application.RateLimitProperties;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapServiceException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 出站严格限流测试（评审 P1-3 返修验收）。
 *
 * <p>核心断言：<b>任意滚动 1 秒窗口内的放行次数 ≤ 配置 QPS</b>。
 * 旧实现（容量 = 速率的令牌桶）允许启动瞬间放行 3 个、再补 3 个，
 * 滚动 1 秒可达 6 次，被高德判 429。
 */
class OutboundStrictRateLimitTest {

    @Test
    void rollingOneSecondNeverExceedsQps() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(10_000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        // 记录每次放行时刻（毫秒）
        List<Long> permits = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < 7; i++) {
            limiter.acquirePoi();
            permits.add((System.nanoTime() - start) / 1_000_000);
        }

        // 逐个滑动 1000ms 窗口，统计窗口内放行数
        for (int i = 0; i < permits.size(); i++) {
            long windowStart = permits.get(i);
            long count = permits.stream()
                    .filter(t -> t >= windowStart && t < windowStart + 1000)
                    .count();
            assertThat(count)
                    .as("从第 %d 次（%dms）起 1 秒内放行 %d 次，超过 3QPS", i, windowStart, count)
                    .isLessThanOrEqualTo(3);
        }
    }

    @Test
    void firstCallIsImmediate() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(1000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        long start = System.nanoTime();
        limiter.acquirePoi();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 第一次调用不应等待
        assertThat(elapsedMs).isLessThan(100);
    }

    @Test
    void secondCallWaitsAboutOneThirdSecond() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(2000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        limiter.acquirePoi();
        long start = System.nanoTime();
        limiter.acquirePoi();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 3QPS → 间隔约 334ms；给足容差
        assertThat(elapsedMs).isBetween(250L, 700L);
    }

    @Test
    void poiAndRouteShareTheSamePermitInterval() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(2000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        long start = System.nanoTime();
        limiter.acquirePoi();
        limiter.acquireRoute();     // 必须等待
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMs)
                .as("POI 与 route 共用配额，第二次必须等待")
                .isGreaterThan(250L);
    }

    @Test
    void throwsRateLimitedWhenTimeoutTooShort() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(5);   // 远小于 334ms 间隔
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        limiter.acquirePoi();
        assertThatThrownBy(limiter::acquireRoute)
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.RATE_LIMITED);
    }

    /** 高 QPS 时同样严格：10QPS → 100ms 间隔，1 秒内 10 次。 */
    @Test
    void higherQpsStillStrict() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(10);
        props.setAcquireTimeoutMillis(5000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        List<Long> permits = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < 12; i++) {
            limiter.acquirePoi();
            permits.add((System.nanoTime() - start) / 1_000_000);
        }

        for (int i = 0; i < permits.size(); i++) {
            long windowStart = permits.get(i);
            long count = permits.stream()
                    .filter(t -> t >= windowStart && t < windowStart + 1000)
                    .count();
            assertThat(count).isLessThanOrEqualTo(10);
        }
    }
}