package com.journey.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 限流配置（3.7 §3、§6）。
 *
 * <p>与 {@code data/cache_policy.json} 对齐：
 * {@code qps_per_service=3}；IP 与全局限流为详设 §3 的服务端口径。
 */
@Component
@ConfigurationProperties(prefix = "rate-limit")
public class RateLimitProperties {

    /**
     * 出站【共享】QPS：POI 与 route 共用一个令牌桶。
     *
     * <p>高德 Key 的服务组配额是共享的，分成两个 3QPS 桶会让实际并发打到 6QPS，
     * 真实冒烟已复现 RATE_LIMITED。故按评审口径改为单桶。
     */
    private double sharedQps = 3.0;

    /** 出站 POI 检索 QPS（仅用于观测/兼容，<b>不再单独限流</b>）。 */
    private double poiQps = 3.0;

    /** 出站路径规划 QPS。 */
    private double routeQps = 3.0;

    /** 单 IP 每分钟请求数。 */
    private int ipPerMinute = 60;

    /** 全局每分钟请求数。 */
    private int globalPerMinute = 300;

    /** 出站取令牌的最长等待（毫秒）；超时抛 RATE_LIMITED。 */
    private long acquireTimeoutMillis = 2000;

    /** 入站限流开关（便于压测时关闭）。 */
    private boolean inboundEnabled = true;

    /**
     * 是否信任代理头（{@code X-Forwarded-For} / {@code X-Real-IP}）。
     *
     * <p><b>默认 false</b>：只用 {@code remoteAddr}，避免客户端伪造头绕过限流。
     * 部署在 Quick Tunnel / Cloudflare 后面时才开启。
     */
    private boolean trustProxyHeaders = false;

    public boolean isTrustProxyHeaders() {
        return trustProxyHeaders;
    }

    public void setTrustProxyHeaders(boolean trustProxyHeaders) {
        this.trustProxyHeaders = trustProxyHeaders;
    }

    public double getPoiQps() {
        return poiQps;
    }

    public void setPoiQps(double poiQps) {
        this.poiQps = poiQps;
    }

    public double getSharedQps() {
        return sharedQps;
    }

    public void setSharedQps(double sharedQps) {
        this.sharedQps = sharedQps;
    }

    public double getRouteQps() {
        return routeQps;
    }

    public void setRouteQps(double routeQps) {
        this.routeQps = routeQps;
    }

    public int getIpPerMinute() {
        return ipPerMinute;
    }

    public void setIpPerMinute(int ipPerMinute) {
        this.ipPerMinute = ipPerMinute;
    }

    public int getGlobalPerMinute() {
        return globalPerMinute;
    }

    public void setGlobalPerMinute(int globalPerMinute) {
        this.globalPerMinute = globalPerMinute;
    }

    public long getAcquireTimeoutMillis() {
        return acquireTimeoutMillis;
    }

    public void setAcquireTimeoutMillis(long acquireTimeoutMillis) {
        this.acquireTimeoutMillis = acquireTimeoutMillis;
    }

    public boolean isInboundEnabled() {
        return inboundEnabled;
    }

    public void setInboundEnabled(boolean inboundEnabled) {
        this.inboundEnabled = inboundEnabled;
    }
}