package com.aierp.erp.memory;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class MemoryExecution {
    @Bean("chatMemoryExecutor")
    public ThreadPoolTaskExecutor chatMemoryExecutor() {
        var pool=new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(2);pool.setMaxPoolSize(4);pool.setQueueCapacity(32);
        pool.setThreadNamePrefix("chat-memory-");pool.setWaitForTasksToCompleteOnShutdown(false);
        return pool;
    }
}
