package com.journey.infra.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步任务线程池。
 *
 * <p>校验任务在独立线程池执行，请求线程只负责建任务并立即返回 202。
 * 池很小（核心 2 / 最大 4 / 队列 100）：校验任务本身是 CPU 轻量型，
 * 且并发任务数受「同行程只能有一个运行中任务」约束，不需要更大。
 *
 * <p>拒绝策略用 {@link ThreadPoolExecutor.CallerRunsPolicy}：队列满时退化为同步执行，
 * 宁可慢一点也不要丢任务（调用方是异步入口，不会阻塞用户请求线程）。
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    public static final String VALIDATION_EXECUTOR = "validationExecutor";

    @Bean(name = VALIDATION_EXECUTOR)
    public Executor validationExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(100);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("validation-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}