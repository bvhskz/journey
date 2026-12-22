package com.journey.infra.ratelimit;

import com.journey.api.config.CorsConfig;
import com.journey.api.error.ErrorCode;
import com.journey.application.RateLimitProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 入站限流过滤器（3.7 §3）：IP 每分钟 + 全局每分钟，超限返回 42901 + {@code Retry-After}。
 *
 * <p><b>IP 取值安全</b>：默认只用 {@code remoteAddr}；只有显式配置了
 * {@code rate-limit.trust-proxy-headers=true} 时才读 {@code X-Forwarded-For} 的最后一个值。
 * <b>默认不信任代理头</b>，避免客户端伪造头绕过限流。
 *
 * <p>用滑动窗口（按分钟分桶）计数，内存 Map；单实例足够，多实例需换共享存储（阶段五）。
 *
 * <p>健康检查与文档端点豁免，避免探针被限流。
 */
@Component
public class InboundRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InboundRateLimitFilter.class);

    /** 豁免路径前缀。 */
    private static final String[] WHITELIST = {
            // 健康探针：容器/K8s 会高频调用，不能被限流误伤
            "/api/health",
            "/actuator", "/v3/api-docs", "/swagger-ui", "/openapi.yaml"
    };

    private final RateLimitProperties properties;
    private final CorsConfig corsConfig;

    /** 每 IP 的当前分钟计数；key = ip + "|" + minuteEpoch。 */
    private final Map<String, AtomicLong> perIp = new ConcurrentHashMap<>();
    /** 全局当前分钟计数。 */
    private volatile long globalMinute = -1;
    private final AtomicLong globalCounter = new AtomicLong();

    /**
     * Spring 注入用。
     *
     * <p>用 {@link ObjectProvider} 而非直接注入：{@code @WebMvcTest} 只加载 Web 层，
     * 不加载 {@code @ConfigurationProperties}，直接注入会导致所有 Controller 测试启动失败。
     * 缺失时按默认值工作（限流仍然生效，只是配置不可覆盖）。
     */
    public InboundRateLimitFilter(ObjectProvider<RateLimitProperties> propertiesProvider) {
        this(propertiesProvider, null);
    }

    @Autowired
    public InboundRateLimitFilter(ObjectProvider<RateLimitProperties> propertiesProvider,
                                 CorsConfig corsConfig) {
        this.properties = propertiesProvider.getIfAvailable(RateLimitProperties::new);
        this.corsConfig = corsConfig;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!properties.isInboundEnabled() || isWhitelisted(request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }

        long minute = Instant.now().getEpochSecond() / 60;

        // 全局
        if (minute != globalMinute) {
            synchronized (this) {
                if (minute != globalMinute) {
                    globalMinute = minute;
                    globalCounter.set(0);
                }
            }
        }
        if (globalCounter.incrementAndGet() > properties.getGlobalPerMinute()) {
            reject(request, response, properties.getGlobalPerMinute(), "全局");
            return;
        }

        // 每 IP
        String ip = resolveClientIp(request);
        String key = ip + "|" + minute;
        long count = perIp.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        if (count > properties.getIpPerMinute()) {
            reject(request, response, properties.getIpPerMinute(), "IP");
            return;
        }
        // 惰性清理上一分钟的键，避免无限增长
        if (perIp.size() > 10_000) {
            String stale = ip + "|" + (minute - 1);
            perIp.remove(stale);
        }

        chain.doFilter(request, response);
    }

    /** 写 42901 响应，{@code Retry-After} 为距下一分钟开始的秒数。 */
    private void reject(HttpServletRequest request, HttpServletResponse response,
                        int limit, String scope) throws IOException {
        long now = Instant.now().getEpochSecond();
        long retryAfter = 60 - (now % 60);
        if (retryAfter <= 0) {
            retryAfter = 60;
        }
        log.warn("Inbound rate limit exceeded: scope={}, limit={}/min", scope, limit);

        if (corsConfig != null) {
            corsConfig.applyErrorResponseHeaders(request, response);
        }
        response.setStatus(ErrorCode.TOO_MANY_REQUESTS.getHttpStatus().value());
        response.setHeader("Retry-After", String.valueOf(retryAfter));
        response.setContentType("application/json;charset=UTF-8");
        // traceId 与统一响应契约一致：优先取 MDC（TraceIdFilter 已写入）
        String traceId = org.slf4j.MDC.get("traceId");
        if (traceId == null) {
            traceId = "";
        }
        String body = "{\"status\":42901,\"message\":\"请求过于频繁，请稍后再试\","
                + "\"success\":false,\"data\":null,\"traceId\":\"" + traceId + "\"}";
        response.getWriter().write(body);
    }

    /**
     * 解析客户端 IP。
     *
     * <p><b>默认只用 remoteAddr</b>；只有显式开启 {@code trust-proxy-headers} 才读
     * {@code X-Forwarded-For}（取最后一个，即最靠近本服务的代理写入的值）。
     * 这样即使在 Quick Tunnel / Cloudflare 后面，也不会被客户端伪造头绕过。
     */
    String resolveClientIp(HttpServletRequest request) {
        if (!properties.isTrustProxyHeaders()) {
            return request.getRemoteAddr();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            // 取最后一个非空值
            String[] parts = forwarded.split(",");
            for (int i = parts.length - 1; i >= 0; i--) {
                String candidate = parts[i].trim();
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }

    private static boolean isWhitelisted(String uri) {
        if (uri == null) {
            return false;
        }
        for (String prefix : WHITELIST) {
            if (uri.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** 仅供测试：清空计数。 */
    void resetForTest() {
        perIp.clear();
        globalMinute = -1;
        globalCounter.set(0);
    }
}