package com.journey.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 缓存与限流配置（3.7 §3、§6）。
 *
 * <p>与 {@code data/cache_policy.json} 对齐，<b>不产生第二套 TTL 口径</b>：
 * 该文件是详设口径，本类是运行时覆盖点，默认值与之一致。
 */
@Component
@ConfigurationProperties(prefix = "cache")
public class CacheProperties {

    /** L1 进程内 TTL（分钟），对应 cache_policy 的 l1_ttl_min。 */
    private long l1TtlMinutes = 60;

    /** L1 容量上限（条）。热 Key 场景，进程内无需太大。 */
    private long l1MaxSize = 2000;

    /** 负缓存 TTL（分钟），对应 cache_policy 的 negative_ttl_min。 */
    private long negativeTtlMinutes = 30;

    /** 缓存开关；关闭后装饰器直通适配器（便于排障）。 */
    private boolean enabled = true;

    public long getL1TtlMinutes() {
        return l1TtlMinutes;
    }

    public void setL1TtlMinutes(long l1TtlMinutes) {
        this.l1TtlMinutes = l1TtlMinutes;
    }

    public long getL1MaxSize() {
        return l1MaxSize;
    }

    public void setL1MaxSize(long l1MaxSize) {
        this.l1MaxSize = l1MaxSize;
    }

    public long getNegativeTtlMinutes() {
        return negativeTtlMinutes;
    }

    public void setNegativeTtlMinutes(long negativeTtlMinutes) {
        this.negativeTtlMinutes = negativeTtlMinutes;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}