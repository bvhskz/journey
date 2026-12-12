package com.journey.infra.cache;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * 缓存策略装配。
 *
 * <p>{@link CachePolicy} 不是组件（它是从 {@code classpath:demo/cache_policy.json} 读出的
 * 不可变策略对象），这里显式声明为单例 bean，供 {@link CachedMapDecorator} 注入。
 */
@Configuration
public class CachePolicyConfig {

    /**
     * 读 {@code cache_policy.json} 构造策略对象。
     *
     * <p>文件缺失或解析失败时退化为保守默认值（不影响启动），并打 WARN 日志。
     */
    @Bean
    public CachePolicy cachePolicy(ObjectMapper objectMapper) {
        return CachePolicy.load(objectMapper);
    }
}