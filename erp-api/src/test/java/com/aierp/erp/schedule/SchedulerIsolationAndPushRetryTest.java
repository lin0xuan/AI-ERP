package com.aierp.erp.schedule;

import com.aierp.common.AjaxResult;
import com.aierp.erp.config.MybatisPlusConfig;
import com.aierp.erp.controller.SysMessageController;
import com.aierp.erp.insight.InsightScheduler;
import com.aierp.erp.insight.SpringAlertPublisher;
import com.aierp.erp.memory.MemoryMaintenance;
import com.aierp.erp.mq.MqConsumer;
import com.aierp.erp.notify.DingTalkNotifier;
import com.aierp.erp.notify.FeishuNotifier;
import com.aierp.erp.notify.NotifierService;
import com.aierp.erp.notify.WeChatNotifier;
import com.aierp.erp.serviceImpl.MessageScheduler;
import com.aierp.erp.serviceImpl.SysMessageServiceImpl;
import com.aierp.erp.serviceImpl.ai.AiOrchestrationService;
import com.aierp.erp.serviceImpl.ai.AiToolsetFactory;
import com.aierp.erp.testutil.TestSchemaLoader;
import com.aierp.mapper.SysConfigMapper;
import com.aierp.mapper.SysMessageMapper;
import com.aierp.model.entity.SysAlertChannel;
import com.aierp.model.entity.SysConfig;
import com.aierp.model.vo.SalesDailyVo;
import com.aierp.service.ISysAlertChannelService;
import com.aierp.service.ISysMessageService;
import com.aierp.service.ISysUserService;
import com.aierp.service.OGoodsInventoryService;
import com.aierp.service.OGoodsSkuService;
import com.aierp.service.OOrderService;
import com.aierp.service.ShopRefundService;
import com.aierp.service.SysConfigService;
import com.aierp.service.SysPermissionService;
import com.aierp.sse.SseService;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * M-09：调度线程池隔离、LLM 巡检有界异步化、AI 预警业务指纹去重与长度/级别白名单、
 * 外部推送渠道缺失状态 5、失败重试原子认领 + 最大重试死信 + Redis 分布式任务锁。
 */
class SchedulerIsolationAndPushRetryTest {

    private final List<ThreadPoolTaskExecutor> executorsToClose = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (ThreadPoolTaskExecutor ex : executorsToClose) {
            try {
                ex.shutdown();
            } catch (Exception ignored) {
            }
        }
        executorsToClose.clear();
    }

    private static String scheduledPool(String className, String methodName, Class<?>... params) throws Exception {
        Class<?> cls = Class.forName(className);
        Method m = cls.getMethod(methodName, params);
        Scheduled s = m.getAnnotation(Scheduled.class);
        assertNotNull(s, className + "." + methodName + " 必须有 @Scheduled");
        return s.scheduler();
    }

    @Test
    @Timeout(30)
    void scheduledTasksUseIsolatedSchedulersAndHeartbeatPoolNeverStarves() throws Exception {
        assertEquals("sseHeartbeatScheduler", scheduledPool("com.aierp.sse.SseService", "sendHeartbeats"),
                "SSE 30s 心跳必须绑定独立单线程调度池");
        assertEquals("longTaskScheduler", scheduledPool("com.aierp.erp.serviceImpl.MessageScheduler", "run"),
                "30 分钟巡检必须绑定长耗时任务池");
        assertEquals("longTaskScheduler", scheduledPool("com.aierp.erp.serviceImpl.MessageScheduler", "retryFailedNotify"),
                "失败推送重试必须绑定长耗时任务池");
        assertEquals("longTaskScheduler", scheduledPool("com.aierp.erp.memory.MemoryMaintenance", "tick"),
                "记忆维护必须绑定长耗时任务池");
        assertEquals("longTaskScheduler", scheduledPool("com.aierp.erp.insight.InsightScheduler", "scheduledDailyBrief"),
                "含 LLM 的经营简报任务必须绑定长耗时任务池");

        try {
            Class.forName("com.aierp.erp.memory.MemoryExecution").getDeclaredMethod("taskScheduler");
            throw new AssertionError("MemoryExecution 不得继续声明与主调度池重名的 2 线程 taskScheduler Bean");
        } catch (NoSuchMethodException expected) {
            // 符合预期：统一由独立调度池配置类声明 @Primary taskScheduler
        }

        Class<?> configCls;
        try {
            configCls = Class.forName("com.aierp.erp.config.SchedulerPoolConfig");
        } catch (ClassNotFoundException e) {
            throw new AssertionError("缺少调度池隔离配置类 com.aierp.erp.config.SchedulerPoolConfig", e);
        }

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(configCls)) {
            ThreadPoolTaskScheduler defaultSched = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
            ThreadPoolTaskScheduler heartbeatSched = context.getBean("sseHeartbeatScheduler", ThreadPoolTaskScheduler.class);
            ThreadPoolTaskScheduler longTaskSched = context.getBean("longTaskScheduler", ThreadPoolTaskScheduler.class);

            assertNotSame(defaultSched, heartbeatSched);
            assertNotSame(longTaskSched, heartbeatSched);
            assertNotSame(defaultSched, longTaskSched);
            assertEquals(1, ((java.util.concurrent.ScheduledThreadPoolExecutor) heartbeatSched.getScheduledExecutor()).getCorePoolSize(), "心跳调度池核心线程数必须是 1，绝不与长任务争抢");
            assertTrue(((java.util.concurrent.ScheduledThreadPoolExecutor) longTaskSched.getScheduledExecutor()).getCorePoolSize() >= 8, "长耗时调度池 corePoolSize 应 >= 8，实际=" + ((java.util.concurrent.ScheduledThreadPoolExecutor) longTaskSched.getScheduledExecutor()).getCorePoolSize());
            assertTrue(((java.util.concurrent.ScheduledThreadPoolExecutor) defaultSched.getScheduledExecutor()).getCorePoolSize() >= 4, "默认 @Primary 调度池 corePoolSize 应 >= 4，实际=" + ((java.util.concurrent.ScheduledThreadPoolExecutor) defaultSched.getScheduledExecutor()).getCorePoolSize());
            assertEquals("sse-heartbeat-", heartbeatSched.getThreadNamePrefix());
            assertEquals("long-task-", longTaskSched.getThreadNamePrefix());
            assertEquals("erp-scheduler-", defaultSched.getThreadNamePrefix());
            assertTrue(context.getBean("taskScheduler") == defaultSched, "taskScheduler 必须是容器主 @Primary TaskScheduler");

            // 模拟长任务池 6 个任务同时阻塞（模拟慢 LLM/HTTP），验证心跳线程仍能即时执行
            CountDownLatch blockersStarted = new CountDownLatch(6);
            CountDownLatch releaseBlockers = new CountDownLatch(1);
            try {
                for (int i = 0; i < 6; i++) {
                    longTaskSched.getScheduledExecutor().execute(() -> {
                        blockersStarted.countDown();
                        try {
                            releaseBlockers.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                }
                assertTrue(blockersStarted.await(3, TimeUnit.SECONDS), "长任务池应已占用 6 个阻塞线程");
                long t0 = System.nanoTime();
                Future<String> hb = heartbeatSched.getScheduledExecutor().submit(() -> Thread.currentThread().getName());
                String threadName = hb.get(1, TimeUnit.SECONDS);
                long hbMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                assertTrue(threadName.startsWith("sse-heartbeat-"), "心跳必须运行在独立心跳线程: " + threadName);
                assertTrue(hbMs < 500, "长任务阻塞期间心跳延迟必须 < 500ms，实际=" + hbMs);
            } finally {
                releaseBlockers.countDown();
            }

            ThreadPoolTaskExecutor aiExec = context.getBean("aiInspectionExecutor", ThreadPoolTaskExecutor.class);
            assertEquals("ai-inspect-", aiExec.getThreadNamePrefix());
            assertTrue(aiExec.getThreadPoolExecutor().getQueue().remainingCapacity() < 100_000,
                    "AI 巡检执行队列必须有界，禁止无界堆积");
            assertTrue(aiExec.getCorePoolSize() >= 1 && aiExec.getMaxPoolSize() >= aiExec.getCorePoolSize());
        }
    }

    @Test
    @Timeout(40)
    void llmInspectionRunsOnBoundedExecutorOffSchedulerThreadAndDedupsByMetric() throws Exception {
        JdbcTemplate jdbc = setupH2MessageTable();
        ISysMessageService messageService = realMessageService(jdbc);

        // 其余非 AI 检查全部返回无异常数据，隔离只验证 AI 巡检分支
        OOrderService orderService = genericMock(OOrderService.class, "getTodaySalesDaily", salesVo(123.45), "count", 0L);
        OGoodsSkuService skuService = genericMock(OGoodsSkuService.class, "list", List.of());
        OGoodsInventoryService inventoryService = genericMock(OGoodsInventoryService.class, "list", List.of());
        ShopRefundService refundService = genericMock(ShopRefundService.class, "count", 0L);

        AtomicBoolean channelsEnabled = new AtomicBoolean(false);
        AtomicInteger pushCalls = new AtomicInteger();
        NotifierService notifier = mockNotifier(channelsEnabled, pushCalls, null, null);

        AiOrchestrationService orchestration = mock(AiOrchestrationService.class);
        Class<?> aiConfigType = orchestration.getClass().getMethod("getDefaultConfig").getReturnType();
        Object defaultCfg = mock(aiConfigType);
        doReturn(defaultCfg).when(orchestration).getDefaultConfig();

        AiToolsetFactory toolsetFactory = mock(AiToolsetFactory.class);
        AiToolsetFactory.Toolset emptyToolset = new AiToolsetFactory.Toolset(
                null, null, null, null, null, null, null, null, null, null, null);
        when(toolsetFactory.forScope(any())).thenReturn(emptyToolset);

        ConcurrentLinkedQueue<String> llmThreadNames = new ConcurrentLinkedQueue<>();
        AtomicInteger llmCalls = new AtomicInteger();
        String longTitle = "标题前缀".repeat(80); // 320 字符 > varchar(200)
        String longContent = "详细内容段".repeat(500); // 2500 字符 > 2000

        JSONArray items = new JSONArray();
        items.add(aiItem("urgent", "refund_rate", "退款率异常飙升", "近一小时退款率大幅升高"));
        items.add(aiItem("high", "refund_rate", "换一种说法的退款异常", "模型改写了标题但指标相同"));
        items.add(aiItem("low", "stock_low_metric", longTitle, longContent));
        items.add(aiItem(null, null, null, null));

        ChatClient chatClient = mock(ChatClient.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        var spec = chatClient.prompt();
        when(chatClient.prompt()).thenReturn(spec);
        when(spec.user(anyString())).thenReturn(spec);
        var callSpec = spec.call();
        when(spec.call()).thenReturn(callSpec);
        when(callSpec.content()).thenAnswer(inv -> {
            llmCalls.incrementAndGet();
            llmThreadNames.add(Thread.currentThread().getName());
            Thread.sleep(1500); // 慢模型响应：用于证明调度线程不会被阻塞 1.5s
            return items.toJSONString();
        });
        doReturn(chatClient).when(orchestration).buildDefaultChatClient(any(Object[].class));

        SysConfigMapper configMapper = mock(SysConfigMapper.class);
        when(configMapper.selectList(any())).thenReturn(List.of());

        FakeRedisSupport redisSupport = new FakeRedisSupport();
        StringRedisTemplate redis = redisSupport.template;
        ThreadPoolTaskExecutor aiExecutor = newAiExecutor("ai-inspect-");

        Object lock = newLockIfPresent(redis);
        MessageScheduler scheduler = instantiateMessageScheduler(
                orderService, skuService, inventoryService, refundService, messageService,
                orchestration, toolsetFactory, notifier, mock(SseService.class),
                mock(SysConfigService.class), configMapper, redis, aiExecutor, lock);

        long t0 = System.nanoTime();
        scheduler.run();
        long runElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue(runElapsedMs < 1000,
                "30 分钟巡检 @Scheduled 方法不得同步阻塞等待慢 LLM（1500ms），实际耗时=" + runElapsedMs + "ms");

        // 等待异步 AI 任务把结果落库（期望 3 条：refund_rate 去重 1 条 + stock_low_metric 1 条 + 兜底指纹 1 条）
        long deadline = System.currentTimeMillis() + 10000;
        Integer aiCount = 0;
        while (System.currentTimeMillis() < deadline) {
            aiCount = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message WHERE type='ai_analysis'", Integer.class);
            if (llmCalls.get() >= 1 && aiCount != null && aiCount == 3) {
                Thread.sleep(400); // 确认无后续重复写入
                aiCount = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message WHERE type='ai_analysis'", Integer.class);
                break;
            }
            Thread.sleep(100);
        }
        assertEquals(3, aiCount, "AI 预警必须按业务指标指纹去重（同指标不同标题只发 1 条），实际入库条数=" + aiCount);
        assertEquals(1, llmCalls.get(), "首轮异步 AI 巡检只调用模型 1 次");

        String llmThread = llmThreadNames.peek();
        assertNotNull(llmThread);
        assertTrue(llmThread.startsWith("ai-inspect"), "LLM 阻塞调用必须在有界 aiInspectionExecutor 执行，实际线程=" + llmThread);
        assertFalse(llmThread.startsWith("ForkJoinPool.commonPool"), "禁止使用公共 ForkJoinPool 跑阻塞网络 LLM");

        List<Map<String, Object>> aiRows = jdbc.queryForList("SELECT * FROM sys_message WHERE type='ai_analysis'");
        for (Map<String, Object> row : aiRows) {
            Object lv = row.get("level");
            assertTrue(Set.of("high", "medium", "low").contains(String.valueOf(lv)), "AI level 必须在白名单内: " + lv);
            String title = (String) row.get("title");
            String content = (String) row.get("content");
            assertNotNull(title, "title 列 NOT NULL，兜底非空");
            assertFalse(title.isBlank(), "title 不得为空白");
            assertTrue(title.length() <= 200, "title 截断到 <=200，实际长度=" + title.length());
            assertNotNull(content, "content 非空兜底，防 Map.of NPE");
            assertTrue(content.length() <= 2000, "content 截断到 <=2000，实际长度=" + content.length());
            int notifyStatus = ((Number) row.get("notify_status")).intValue();
            if (notifyStatus != 1 && notifyStatus != 5) {
                fail("无启用外部渠道时无需外发成功的告警不得置 2 进入重试队列，实际 notify_status=" + notifyStatus);
            }
            assertEquals(5, notifyStatus, "无启用外部推送渠道时 AI 告警应为状态 5（仅站内信），不得标记 1 假装已外发");
        }
        List<Map<String, Object>> refundRows = aiRows.stream()
                .filter(r -> String.valueOf(r.get("title")).contains("refund_rate")).toList();
        assertEquals(1, refundRows.size(), "同业务指标 refund_rate 只产生一条持久化预警");
        assertEquals("medium", refundRows.get(0).get("level"), "非白名单 level=urgent 必须归一化为 medium");
        assertEquals(0, pushCalls.get(), "未配置外部渠道时不应调用外部 webhook 推送");

        // 第二轮巡检：指纹窗口内已存在，不得换种说法重复入库/推送
        scheduler.run();
        Thread.sleep(2000);
        Integer aiCountAfterSecond = jdbc.queryForObject("SELECT COUNT(*) FROM sys_message WHERE type='ai_analysis'", Integer.class);
        assertEquals(3, aiCountAfterSecond, "DEDUP_HOURS 窗口内相同业务指标跨轮巡检不得重复入库");
        assertEquals(0, pushCalls.get());
    }

    @Test
    @Timeout(40)
    void failedPushRetryUsesAtomicCasClaimAndMaxFiveRetriesAndDeadLetter() throws Exception {
        JdbcTemplate jdbc = setupH2MessageTable();
        SysMessageServiceImpl service = (SysMessageServiceImpl) realMessageService(jdbc);

        long idA = insertMessage(jdbc, "R-A", 2, 0, LocalDateTime.now().minusMinutes(30), 1);
        long idB = insertMessage(jdbc, "R-B-exhausted", 2, 5, LocalDateTime.now().minusMinutes(30), 1);
        long idC = insertMessage(jdbc, "R-C-processing", 3, 1, LocalDateTime.now().minusMinutes(2), 1);
        long idD = insertMessage(jdbc, "R-D-stale-processing", 3, 1, LocalDateTime.now().minusMinutes(30), 1);
        long idE = insertMessage(jdbc, "R-E-station-only", 5, 0, LocalDateTime.now().minusMinutes(30), 1);

        List<SysMessageEntityView> failed = readFailedViews(service);
        Set<Long> ids = failed.stream().map(SysMessageEntityView::id).collect(java.util.stream.Collectors.toSet());
        assertTrue(ids.contains(idA), "失败待重试 status=2 且超时 10 分钟应可被取出");
        assertTrue(ids.contains(idD), "超过 15 分钟未完成认领（进程崩溃残留 status=3）必须可回收重试");
        assertFalse(ids.contains(idB), "已达到最大重试 5 次的记录绝不能再被取出");
        assertFalse(ids.contains(idC), "刚认领正在推送中的 status=3 记录绝不能被并发取出");
        assertFalse(ids.contains(idE), "状态 5（仅站内信）不属于失败重试集合");

        // 1. 同一条记录 8 线程并发原子认领：必须恰好 1 个成功，其余 7 个立即 false，绝不发重复 webhook
        long claimRaceId = insertMessage(jdbc, "R-RACE", 2, 0, LocalDateTime.now().minusMinutes(30), 1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch fire = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                fire.await(3, TimeUnit.SECONDS);
                return callClaim(service, claimRaceId);
            }));
        }
        assertTrue(ready.await(3, TimeUnit.SECONDS));
        fire.countDown();
        int successClaims = 0;
        for (Future<Boolean> f : futures) {
            if (f.get(5, TimeUnit.SECONDS)) successClaims++;
        }
        pool.shutdownNow();
        assertEquals(1, successClaims, "多线程并发 claimFailedNotify 同一条消息必须 CAS 只有一个胜者，实际胜数=" + successClaims);
        assertFalse(callClaim(service, claimRaceId), "刚被认领（status=3 新鲜）再次认领必须返回 false");
        Map<String, Object> rowAfterClaim = jdbc.queryForMap("SELECT notify_status, notify_retry_count FROM sys_message WHERE id=?", claimRaceId);
        assertEquals(3, ((Number) rowAfterClaim.get("notify_status")).intValue());
        assertEquals(1, ((Number) rowAfterClaim.get("notify_retry_count")).intValue(), "认领时原子递增 notify_retry_count");

        // 2. 本次认领推送失败但重试次数未达 5：回到 status=2 并刷新 notify_time 进入退避
        callComplete(service, claimRaceId, false);
        Map<String, Object> rowAfterFail = jdbc.queryForMap("SELECT notify_status, notify_retry_count FROM sys_message WHERE id=?", claimRaceId);
        assertEquals(2, ((Number) rowAfterFail.get("notify_status")).intValue());
        assertEquals(1, ((Number) rowAfterFail.get("notify_retry_count")).intValue());

        // 3. 第 5 次重试仍失败 → 进入死信 status=4，永不再被取出/认领；成功则置 1
        long deadId = insertMessage(jdbc, "R-DEAD", 2, 4, LocalDateTime.now().minusMinutes(30), 1);
        assertTrue(callClaim(service, deadId), "第 5 次重试（retryCount 4->5）允许认领");
        callComplete(service, deadId, false);
        Integer deadStatus = jdbc.queryForObject("SELECT notify_status FROM sys_message WHERE id=?", Integer.class, deadId);
        assertEquals(4, deadStatus, "第 5 次重试失败必须置死信状态 4，不再无限骚扰外部接口");
        assertFalse(callClaim(service, deadId), "死信记录禁止再次认领");

        assertTrue(callClaim(service, idA));
        callComplete(service, idA, true);
        Integer okStatus = jdbc.queryForObject("SELECT notify_status FROM sys_message WHERE id=?", Integer.class, idA);
        assertEquals(1, okStatus, "推送成功置 1");
        assertFalse(callClaim(service, idB), "已达 5 次的 B 行不可认领");
    }

    @Test
    @Timeout(40)
    void scheduledAndManualRetryNeverDoublePushAcrossInstancesAndRespectDistributedLock() throws Exception {
        JdbcTemplate jdbc = setupH2MessageTable();
        SysMessageServiceImpl service = (SysMessageServiceImpl) realMessageService(jdbc);
        SysConfigMapper configMapper = mock(SysConfigMapper.class);
        when(configMapper.selectList(any())).thenReturn(List.of());

        long r1 = insertMessage(jdbc, "并发-1", 2, 0, LocalDateTime.now().minusMinutes(30), 1);
        long r2 = insertMessage(jdbc, "并发-2", 2, 0, LocalDateTime.now().minusMinutes(30), 1);
        long r3 = insertMessage(jdbc, "并发-3", 2, 0, LocalDateTime.now().minusMinutes(30), 1);

        // 模拟两个独立应用实例（各自独立本地 Fake Redis 锁视图），靠数据库 CAS 也必须保证不重复外发
        AtomicInteger totalWebhookSends = new AtomicInteger();
        Object pushBarrierLock = new Object();

        NotifierService n1 = slowNotifier(totalWebhookSends, pushBarrierLock);
        NotifierService n2 = slowNotifier(totalWebhookSends, pushBarrierLock);
        MessageScheduler s1 = buildSchedulerWithDeps(service, n1, new FakeStringRedisTemplateAdapter().template, configMapper);
        MessageScheduler s2 = buildSchedulerWithDeps(service, n2, new FakeStringRedisTemplateAdapter().template, configMapper);

        CountDownLatch startBoth = new CountDownLatch(1);
        Thread t1 = new Thread(() -> {
            awaitUninterruptibly(startBoth);
            s1.retryFailedNotify();
        }, "instance-1-retry");
        Thread t2 = new Thread(() -> {
            awaitUninterruptibly(startBoth);
            s2.retryFailedNotify();
        }, "instance-2-retry");
        t1.start();
        t2.start();
        startBoth.countDown();
        t1.join(15000);
        t2.join(15000);

        assertEquals(3, totalWebhookSends.get(),
                "两个实例并发执行 retryFailedNotify 时同一批失败消息总共只能外发 3 次，实际外发次数=" + totalWebhookSends.get());
        for (long id : new long[]{r1, r2, r3}) {
            Integer st = jdbc.queryForObject("SELECT notify_status FROM sys_message WHERE id=?", Integer.class, id);
            assertEquals(1, st, "推送成功后状态应为 1, id=" + id);
        }

        // 分布式任务锁：模拟另一实例已持有 retry 锁 → 本实例直接跳过，不外发任何 webhook
        FakeStringRedisTemplateAdapter sharedRedis = new FakeStringRedisTemplateAdapter();
        sharedRedis.template.opsForValue().setIfAbsent("erp:lock:message-retry", "other-instance-token", Duration.ofMinutes(9));
        MessageScheduler s3 = buildSchedulerWithDeps(service, n1, sharedRedis.template, configMapper);
        jdbc.update("UPDATE sys_message SET notify_status=2, notify_time=? WHERE id=?",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(30)), r1);
        int before = totalWebhookSends.get();
        s3.retryFailedNotify();
        assertEquals(before, totalWebhookSends.get(), "已持有 erp:lock:message-retry 分布式锁时本实例不得执行外发");
        assertTrue(sharedRedis.template.opsForValue().get("erp:lock:message-retry").equals("other-instance-token"),
                "非锁持有者绝不能释放他人的分布式锁");

        // 手动重试接口 SysMessageController.retryNotify 多线程并发点击：同样按行原子认领，绝不重复外发
        jdbc.update("UPDATE sys_message SET notify_status=2, notify_time=? WHERE id IN (?, ?)",
                Timestamp.valueOf(LocalDateTime.now().minusMinutes(30)), r1, r2);
        int manualBefore = totalWebhookSends.get();
        SysMessageController controller = new SysMessageController(service, n1);
        CountDownLatch manualStart = new CountDownLatch(1);
        ExecutorService twoAdmins = Executors.newFixedThreadPool(2);
        List<Future<AjaxResult>> adminResults = List.of(
                twoAdmins.submit(() -> { manualStart.await(); return controller.retryNotify(); }),
                twoAdmins.submit(() -> { manualStart.await(); return controller.retryNotify(); })
        );
        manualStart.countDown();
        for (Future<AjaxResult> f : adminResults) f.get(10, TimeUnit.SECONDS);
        twoAdmins.shutdownNow();
        assertEquals(2, totalWebhookSends.get() - manualBefore,
                "两个管理员并发点击手动重试，2 条失败消息总共只能外发 2 次，实际外发=" + (totalWebhookSends.get() - manualBefore));
    }

    @Test
    @Timeout(30)
    void noChannelStatusIsFiveAndMqAndInsightAndManualRetryNeverFakeSuccess() throws Exception {
        JdbcTemplate jdbc = setupH2MessageTable();
        ISysMessageService messageService = realMessageService(jdbc);

        List<SysAlertChannel> channels = new ArrayList<>(); // 初始无任何启用渠道
        ISysAlertChannelService channelService = mock(ISysAlertChannelService.class, inv -> {
            String name = inv.getMethod().getName();
            if ("listEnabledChannels".equals(name) || "list".equals(name)) {
                return new ArrayList<>(channels);
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(inv);
        });
        FeishuNotifier feishu = mock(FeishuNotifier.class);
        DingTalkNotifier ding = mock(DingTalkNotifier.class);
        WeChatNotifier wechat = mock(WeChatNotifier.class);
        when(feishu.notify(any(), any(), any())).thenReturn(true);
        NotifierService notifier = new NotifierService(channelService, feishu, ding, wechat);

        // 1. NotifierService：空渠道时 notifyAll 不得返回 true（假外发成功），并提供 hasEnabledChannels()
        assertFalse(notifier.notifyAll("测试标题", "测试内容"), "没有任何启用外部渠道时 notifyAll 返回 true 属于假成功");
        Object hasChannels = invokeRequired(notifier, "hasEnabledChannels", new Class<?>[0]);
        assertEquals(Boolean.FALSE, hasChannels, "空渠道 hasEnabledChannels 必须为 false");
        assertTrue(messageService.getFailedNotify().isEmpty());

        // 2. MqConsumer：无外部渠道时只落站内信，notify_status 必须是 5 而非 1
        MqConsumer mq = new MqConsumer(messageService, notifier);
        mq.handleOrderMessage("订单同步报文示例");
        Integer mqStatus = jdbc.queryForObject("SELECT notify_status FROM sys_message ORDER BY id DESC LIMIT 1", Integer.class);
        assertEquals(5, mqStatus, "MqConsumer 在无外部渠道时把消息标成 1（外发成功）是假成功，必须为状态 5");
        verify(feishu, never()).notify(any(), any(), any());

        // 3. SpringAlertPublisher：needNotify=true 但无渠道 → 状态 5；有渠道且发送成功 → 状态 1
        SseService sse = mock(SseService.class);
        ISysUserService userService = mock(ISysUserService.class);
        SysPermissionService permService = mock(SysPermissionService.class);
        SpringAlertPublisher publisher = new SpringAlertPublisher(messageService, notifier, sse, userService, permService);
        publisher.publish("refund_excess", "high", "退款率告警", "测试内容", "/refund", true);
        Integer insightNoChannel = jdbc.queryForObject("SELECT notify_status FROM sys_message ORDER BY id DESC LIMIT 1", Integer.class);
        assertEquals(5, insightNoChannel, "SpringAlertPublisher 无启用外部渠道时必须标状态 5 而非成功 1");

        SysAlertChannel ch = new SysAlertChannel();
        ch.setChannelType("FEISHU");
        ch.setChannelName("运营群");
        ch.setWebhookUrl("https://example.com/fake-webhook");
        ch.setStatus(1);
        channels.add(ch);
        assertEquals(Boolean.TRUE, invokeRequired(notifier, "hasEnabledChannels", new Class<?>[0]));
        publisher.publish("refund_excess", "high", "退款率告警-已配置渠道", "测试内容", "/refund", true);
        Integer insightWithChannel = jdbc.queryForObject("SELECT notify_status FROM sys_message ORDER BY id DESC LIMIT 1", Integer.class);
        assertEquals(1, insightWithChannel, "配置渠道且推送成功后才允许标记状态 1");
        verify(feishu, times(1)).notify(eq("https://example.com/fake-webhook"), any(), any());

        // 4. 手动重试接口在无启用渠道时必须明确报错（非 200），不调用外发，不把状态改成 1
        jdbc.update("DELETE FROM sys_message");
        long failedId = insertMessage(jdbc, "手动重试-无渠道", 2, 0, LocalDateTime.now().minusMinutes(30), 1);
        channels.clear();
        SysMessageController controller = new SysMessageController(messageService, notifier);
        AjaxResult res = controller.retryNotify();
        int code = ((Number) res.get("code")).intValue();
        assertNotEquals(200, code, "无启用外部渠道时手动重试返回 code=200 成功属于假成功");
        Integer st = jdbc.queryForObject("SELECT notify_status FROM sys_message WHERE id=?", Integer.class, failedId);
        assertEquals(2, st, "无外部渠道时手动重试不得把失败记录改成成功 1");
    }

    // ---------- 辅助装配与反射兼容工具 ----------

    private static SalesDailyVo salesVo(double amount) {
        SalesDailyVo v = new SalesDailyVo();
        v.setAmount(amount);
        v.setCount(1);
        return v;
    }

    private static JSONObject aiItem(String level, String metric, String title, String content) {
        JSONObject o = new JSONObject();
        o.put("type", "ai_analysis");
        o.put("level", level);
        o.put("metric", metric);
        o.put("title", title);
        o.put("content", content);
        return o;
    }

    private record SysMessageEntityView(Long id) {
    }

    private static List<SysMessageEntityView> readFailedViews(ISysMessageService service) {
        List<com.aierp.model.entity.SysMessage> list = service.getFailedNotify();
        return list.stream().map(m -> new SysMessageEntityView(m.getId())).toList();
    }

    private static JdbcTemplate setupH2MessageTable() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:sched_msg_" + System.nanoTime() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
                "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        TestSchemaLoader.createTables(jdbc, "sys_message");
        jdbc.execute("ALTER TABLE sys_message ADD COLUMN IF NOT EXISTS notify_retry_count INT NOT NULL DEFAULT 0");
        return jdbc;
    }

    private static ISysMessageService realMessageService(JdbcTemplate jdbc) throws Exception {
        return (ISysMessageService) buildRealServiceWithMapper(jdbc)[0];
    }

    private static Object[] buildRealServiceWithMapper(JdbcTemplate jdbc) throws Exception {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        MybatisPlusInterceptor interceptor = new MybatisPlusConfig().mybatisPlusInterceptor();
        MybatisSqlSessionFactoryBean fb = new MybatisSqlSessionFactoryBean();
        fb.setDataSource(jdbc.getDataSource());
        fb.setConfiguration(configuration);
        fb.setPlugins(interceptor);
        configuration.addMapper(SysMessageMapper.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), com.aierp.model.entity.SysMessage.class);
        SqlSessionFactory ssf = fb.getObject();
        SqlSessionTemplate sst = new SqlSessionTemplate(ssf);
        SysMessageMapper mapper = sst.getMapper(SysMessageMapper.class);
        SysMessageServiceImpl impl = new SysMessageServiceImpl(mapper);
        for (Method m : impl.getClass().getMethods()) {
            if (m.getName().equals("setBaseMapper") && m.getParameterCount() == 1) {
                m.invoke(impl, mapper);
                break;
            }
        }
        return new Object[]{impl, mapper};
    }

    private static long insertMessage(JdbcTemplate jdbc, String title, int notifyStatus, int retryCount,
                                      LocalDateTime notifyTime, int needNotify) {
        jdbc.update("INSERT INTO sys_message (type, level, title, content, is_read, need_notify, notify_status, notify_time, notify_retry_count, created_time) "
                        + "VALUES ('ai_analysis', 'high', ?, '内容', 0, ?, ?, ?, ?, ?)",
                title, needNotify, notifyStatus, Timestamp.valueOf(notifyTime), retryCount, Timestamp.valueOf(LocalDateTime.now().minusHours(2)));
        return jdbc.queryForObject("SELECT id FROM sys_message WHERE title=? ORDER BY id DESC LIMIT 1", Long.class, title);
    }

    @SuppressWarnings("unchecked")
    private static boolean callClaim(Object service, long id) throws Exception {
        return (boolean) invokeRequired(service, "claimFailedNotify", new Class<?>[]{Long.class}, id);
    }

    private static void callComplete(Object service, long id, boolean ok) throws Exception {
        invokeRequired(service, "completeNotifyAttempt", new Class<?>[]{Long.class, boolean.class}, id, ok);
    }

    private static Object invokeRequired(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        try {
            Method m = target.getClass().getMethod(name, types);
            return m.invoke(target, args);
        } catch (NoSuchMethodException e) {
            return fail("缺少方法 " + target.getClass().getSimpleName() + "." + name + Arrays.toString(types));
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception ex) throw ex;
            if (c instanceof Error err) throw err;
            throw new RuntimeException(c);
        }
    }

    private static <T> T genericMock(Class<T> type, Object... kv) {
        return mock(type, inv -> {
            String name = inv.getMethod().getName();
            for (int i = 0; i < kv.length; i += 2) {
                if (name.equals(kv[i])) return kv[i + 1];
            }
            Class<?> rt = inv.getMethod().getReturnType();
            if (rt == long.class) return 0L;
            if (rt == int.class) return 0;
            if (rt == boolean.class) return false;
            if (List.class.isAssignableFrom(rt)) return List.of();
            return null;
        });
    }

    private static NotifierService mockNotifier(AtomicBoolean channelsEnabled, AtomicInteger pushCalls,
                                                Supplier<Boolean> pushResult, Integer sleepMs) {
        return mock(NotifierService.class, inv -> {
            String name = inv.getMethod().getName();
            if ("hasEnabledChannels".equals(name)) return channelsEnabled.get();
            if ("notifyAll".equals(name)) {
                pushCalls.incrementAndGet();
                if (sleepMs != null) Thread.sleep(sleepMs);
                return pushResult != null ? pushResult.get() : true;
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(inv);
        });
    }

    private static NotifierService slowNotifier(AtomicInteger totalWebhookSends, Object barrier) {
        return mock(NotifierService.class, inv -> {
            String name = inv.getMethod().getName();
            if ("hasEnabledChannels".equals(name)) return true;
            if ("notifyAll".equals(name)) {
                totalWebhookSends.incrementAndGet();
                Thread.sleep(250);
                return true;
            }
            return org.mockito.Answers.RETURNS_DEFAULTS.answer(inv);
        });
    }

    private static Object newLockIfPresent(StringRedisTemplate redis) {
        try {
            Class<?> cls = Class.forName("com.aierp.erp.notify.RedisTaskLock");
            for (Constructor<?> c : cls.getConstructors()) {
                if (c.getParameterCount() == 1) return c.newInstance(redis);
            }
        } catch (Throwable ignored) {
            // 修复前类不存在，返回 null
        }
        return null;
    }

    private ThreadPoolTaskExecutor newAiExecutor(String prefix) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(2);
        ex.setMaxPoolSize(4);
        ex.setQueueCapacity(32);
        ex.setThreadNamePrefix(prefix);
        ex.initialize();
        executorsToClose.add(ex);
        return ex;
    }

    private MessageScheduler buildSchedulerWithDeps(ISysMessageService messageService, NotifierService notifier,
                                                    StringRedisTemplate redis, SysConfigMapper configMapper) throws Exception {
        OOrderService orderService = genericMock(OOrderService.class, "getTodaySalesDaily", salesVo(100.0), "count", 0L);
        OGoodsSkuService skuService = genericMock(OGoodsSkuService.class, "list", List.of());
        OGoodsInventoryService inventoryService = genericMock(OGoodsInventoryService.class, "list", List.of());
        ShopRefundService refundService = genericMock(ShopRefundService.class, "count", 0L);
        AiOrchestrationService orchestration = mock(AiOrchestrationService.class); // getDefaultConfig null → 不跑 LLM
        AiToolsetFactory toolsetFactory = mock(AiToolsetFactory.class);
        ThreadPoolTaskExecutor aiExec = newAiExecutor("ai-inspect-");
        Object lock = newLockIfPresent(redis);
        return instantiateMessageScheduler(orderService, skuService, inventoryService, refundService, messageService,
                orchestration, toolsetFactory, notifier, mock(SseService.class),
                mock(SysConfigService.class), configMapper, redis, aiExec, lock);
    }

    private static MessageScheduler instantiateMessageScheduler(Object... candidates) throws Exception {
        Class<?> cls = MessageScheduler.class;
        Constructor<?> ctor = Arrays.stream(cls.getConstructors())
                .max(Comparator.comparingInt(Constructor::getParameterCount)).orElseThrow();
        Class<?>[] types = ctor.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            Object found = null;
            for (Object c : candidates) {
                if (c != null && t.isInstance(c)) {
                    found = c;
                    break;
                }
            }
            if (found == null && t.getName().equals("com.aierp.erp.notify.RedisTaskLock")) {
                // lock 参数可能因前面 StringRedisTemplate 匹配而跳过，单独按类型再匹配一次
                for (Object c : candidates) {
                    if (c != null && t.isInstance(c)) {
                        found = c;
                        break;
                    }
                }
            }
            if (found == null && !t.isPrimitive()) {
                // 允许存在但本用例不依赖的可选依赖传 null（例如 RedisTaskLock 类型特殊匹配）
                found = null;
            }
            args[i] = found;
        }
        return (MessageScheduler) ctor.newInstance(args);
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 直接复用 10A 内存 Redis 替身，并支持锁解锁测试。 */
    private static final class FakeRedisSupport {
        final com.aierp.erp.auth.FakeStringRedisTemplate template = new com.aierp.erp.auth.FakeStringRedisTemplate();
    }

    private static final class FakeStringRedisTemplateAdapter {
        final com.aierp.erp.auth.FakeStringRedisTemplate template = new com.aierp.erp.auth.FakeStringRedisTemplate();
    }
}
