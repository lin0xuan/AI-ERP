package com.aierp.common.task;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 启用 Spring 定时调度与异步执行支持。
 * 具体 TaskScheduler / TaskExecutor 线程池 Bean 统一由 erp-api SchedulerPoolConfig 定义，
 * 避免多模块重复声明同名 taskScheduler/taskExecutor Bean 导致覆盖或池隔离失效。
 */
@Configuration
@EnableScheduling
@EnableAsync
public class SchedulingConfiguration {
}
