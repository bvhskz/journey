package com.journey.infra.ratelimit;

import com.journey.application.RateLimitProperties;
import com.journey.domain.enums.UnknownReason;
import com.journey.domain.map.MapServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 限流测试（3.7 §3 验收项）。
 *
 * <p>覆盖：
 * <ul>
 *   <li>出站 3QPS 边界：连续取令牌会被限速，但等待可成功</li>
 *   <li>等待超时抛 {@link MapServiceException}(RATE_LIMITED)</li>
 *   <li>入站 IP / 全局限流 → 429 + Retry-After</li>
 *   <li>健康检查豁免</li>
 *   <li><b>伪造 X-Forwarded-For 不能绕过</b>（默认不信任代理头）</li>
 * </ul>
 */
class RateLimitTest {

    // ---------------------------------------------------------------- 出站

    /**
     * 严格最小间隔：连续调用之间必须等待 1/QPS。
     *
     * <p>旧实现（容量=速率的令牌桶）允许启动瞬间放行 3 个，滚动 1 秒可达 6 次，
     * 被高德判 429（评审 P1-3）。现在 3QPS → 每次间隔约 334ms。
     */
    @Test
    void outboundEnforcesMinimumInterval() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(10_000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        long start = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            limiter.acquirePoi();
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 首次立即，之后 3 次各等 ~334ms → 至少 900ms
        assertThat(elapsedMs)
                .as("4 次调用在 3QPS 下至少需要约 1 秒")
                .isGreaterThanOrEqualTo(800);
    }

    @Test
    void outboundThrowsWhenTimeoutTooShort() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(10);   // 远小于 334ms 间隔
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        limiter.acquirePoi();                     // 第一次立即放行
        assertThatThrownBy(limiter::acquirePoi)   // 第二次必须等待 → 超时
                .isInstanceOf(MapServiceException.class)
                .extracting(e -> ((MapServiceException) e).reason())
                .isEqualTo(UnknownReason.RATE_LIMITED);
    }

    /** P1-3：POI 与 route 共用同一个配额（高德服务组配额共享）。 */
    @Test
    void poiAndRouteShareOneQuota() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(2000);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        long start = System.nanoTime();
        limiter.acquirePoi();
        limiter.acquireRoute();       // 必须等待
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMs)
                .as("POI 与 route 共用配额")
                .isGreaterThan(250L);
    }

    /** 混合调用同样受共享配额约束。 */
    @Test
    void mixedCallsShareQuota() {
        RateLimitProperties props = new RateLimitProperties();
        props.setSharedQps(3);
        props.setAcquireTimeoutMillis(10);
        OutboundRateLimiter limiter = new OutboundRateLimiter(props);

        limiter.acquirePoi();                       // 立即
        assertThatThrownBy(limiter::acquireRoute)   // 立刻就要等 → 超时
                .isInstanceOf(MapServiceException.class);
    }

    // ---------------------------------------------------------------- 入站

    private InboundRateLimitFilter filterWith(RateLimitProperties props) {
        return new InboundRateLimitFilter(new org.springframework.beans.factory.ObjectProvider<>() {
            @Override
            public com.journey.application.RateLimitProperties getObject() {
                return props;
            }

            @Override
            public com.journey.application.RateLimitProperties getIfAvailable() {
                return props;
            }
        });
    }

    private RateLimitProperties strictProps(int ipPerMinute, int globalPerMinute) {
        RateLimitProperties props = new RateLimitProperties();
        props.setIpPerMinute(ipPerMinute);
        props.setGlobalPerMinute(globalPerMinute);
        props.setInboundEnabled(true);
        props.setTrustProxyHeaders(false);
        return props;
    }

    @Test
    void inboundAllowsRequestsUnderLimit() throws Exception {
        InboundRateLimitFilter filter = filterWith(strictProps(5, 100));

        for (int i = 0; i < 5; i++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(newRequest("127.0.0.1"), response, new MockFilterChain());
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void inboundRejectsOverIpLimitWith429() throws Exception {
        InboundRateLimitFilter filter = filterWith(strictProps(2, 100));

        for (int i = 0; i < 2; i++) {
            filter.doFilter(newRequest("10.0.0.1"), new MockHttpServletResponse(), new MockFilterChain());
        }

        MockHttpServletResponse rejected = new MockHttpServletResponse();
        filter.doFilter(newRequest("10.0.0.1"), rejected, new MockFilterChain());

        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(rejected.getHeader("Retry-After")).isNotNull();
        assertThat(Integer.parseInt(rejected.getHeader("Retry-After"))).isBetween(1, 60);
        assertThat(rejected.getContentAsString()).contains("42901");
    }

    @Test
    void inboundRejectsOverGlobalLimit() throws Exception {
        InboundRateLimitFilter filter = filterWith(strictProps(100, 2));

        filter.doFilter(newRequest("10.0.0.1"), new MockHttpServletResponse(), new MockFilterChain());
        filter.doFilter(newRequest("10.0.0.2"), new MockHttpServletResponse(), new MockFilterChain());

        MockHttpServletResponse rejected = new MockHttpServletResponse();
        filter.doFilter(newRequest("10.0.0.3"), rejected, new MockFilterChain());

        assertThat(rejected.getStatus()).isEqualTo(429);
    }

    @Test
    void inboundDoesNotAffectDifferentIps() throws Exception {
        InboundRateLimitFilter filter = filterWith(strictProps(1, 100));

        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilter(newRequest("10.0.0.1"), first, new MockFilterChain());
        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(newRequest("10.0.0.2"), second, new MockFilterChain());

        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(second.getStatus()).isEqualTo(200);
    }

    @Test
    void healthCheckIsWhitelisted() throws Exception {
        InboundRateLimitFilter filter = filterWith(strictProps(0, 0));

        MockHttpServletRequest request = newRequest("10.0.0.1");
        request.setRequestURI("/actuator/health");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 代理头安全（关键）

    @Test
    void forgedForwardedHeaderCannotBypassLimit() throws Exception {
        InboundRateLimitFilter filter = filterWith(strictProps(2, 100));

        // 同一真实 IP，但每次伪造不同的 X-Forwarded-For
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = newRequest("10.0.0.9");
            req.addHeader("X-Forwarded-For", "1.2.3." + i);
            filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        }

        MockHttpServletRequest third = newRequest("10.0.0.9");
        third.addHeader("X-Forwarded-For", "9.9.9.9");
        MockHttpServletResponse rejected = new MockHttpServletResponse();
        filter.doFilter(third, rejected, new MockFilterChain());

        // 默认不信任代理头，必须按 remoteAddr 计数 → 被限流
        assertThat(rejected.getStatus()).isEqualTo(429);
    }

    @Test
    void trustedProxyHeaderIsHonouredWhenEnabled() throws Exception {
        RateLimitProperties props = strictProps(1, 100);
        props.setTrustProxyHeaders(true);
        InboundRateLimitFilter filter = filterWith(props);

        MockHttpServletRequest first = newRequest("127.0.0.1");
        first.addHeader("X-Forwarded-For", "1.1.1.1");
        MockHttpServletResponse ok = new MockHttpServletResponse();
        filter.doFilter(first, ok, new MockFilterChain());
        assertThat(ok.getStatus()).isEqualTo(200);

        // 同一代理 IP 再来一次 → 超限
        MockHttpServletRequest second = newRequest("127.0.0.1");
        second.addHeader("X-Forwarded-For", "1.1.1.1");
        MockHttpServletResponse rejected = new MockHttpServletResponse();
        filter.doFilter(second, rejected, new MockFilterChain());
        assertThat(rejected.getStatus()).isEqualTo(429);
    }

    private static MockHttpServletRequest newRequest(String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/trips");
        request.setRemoteAddr(remoteAddr);
        return request;
    }

    // ---------------------------------------------------------------- 关闭开关

    @Test
    void disabledInboundFilterPassesEverything() throws Exception {
        RateLimitProperties props = strictProps(0, 0);
        props.setInboundEnabled(false);
        InboundRateLimitFilter filter = filterWith(props);

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(newRequest("10.0.0.1"), response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(200);
    }
}