package com.journey.api;

import org.springframework.stereotype.Component;

/**
 * 缓存健康探针（阶段五 5.3）。
 *
 * <p>health 端点用它判断 {@code cache} 组件是否可用：
 * 可用 = {@code UP}，<b>不可用/异常 = {@code DEGRADED}</b>（不触发 503——
 * 缓存降级只影响性能，不影响正确性）。
 *
 * <p>默认实现恒返回 true：L1 是进程内 {@code ConcurrentHashMap}，
 * 除非 OOM 否则不会坏。若后续换成外部缓存（Redis），在这个类里加真实 ping 即可。
 */
public interface HealthCacheProbe {

    boolean isHealthy();

    /** 默认实现：进程内缓存恒可用。 */
    @Component
    class AlwaysHealthy implements HealthCacheProbe {
        @Override
        public boolean isHealthy() {
            return true;
        }
    }
}