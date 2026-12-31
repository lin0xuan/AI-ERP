package com.aierp.erp.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 调度线程池隔离：心跳单线程独立池、LLM/记忆长任务独立池、其余任务走默认 @Primary 池，
 * 避免慢模型、慢 Webhook 阻塞 SSE 30s 心跳。另提供有界 AI 巡检执行器供异步任务使用。
 */
@Configuration
public class SchedulerPoolConfig {

    private static final Logger log = LoggerFactory.getLogger(SchedulerPoolConfig.class);

    @Primary
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        return buildScheduler(8, "erp-scheduler-");
    }

    @Bean
    public ThreadPoolTaskScheduler sseHeartbeatScheduler() {
        return buildScheduler(1, "sse-heartbeat-");
    }

    @Bean
    public ThreadPoolTaskScheduler longTaskScheduler() {
        return buildScheduler(8, "long-task-");
    }

    private ThreadPoolTaskScheduler buildScheduler(int poolSize, String prefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setErrorHandler(t -> log.error("定时任务执行异常（线程池 {}）", prefix, t));
        return scheduler;
    }

    @Bean("aiInspectionExecutor")
    public ThreadPoolTaskExecutor aiInspectionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("ai-inspect-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(5);
        return executor;
    }
}
