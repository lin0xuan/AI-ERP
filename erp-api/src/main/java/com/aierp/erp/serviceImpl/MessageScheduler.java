package com.aierp.erp.serviceImpl;

import com.aierp.erp.alert.AlertRules;
import com.aierp.erp.notify.NotifierService;
import com.aierp.erp.notify.RedisTaskLock;
import com.aierp.erp.operations.ToolDataScope;
import com.aierp.erp.serviceImpl.ai.AiOrchestrationService;
import com.aierp.erp.serviceImpl.ai.AiToolsetFactory;
import com.aierp.mapper.SysConfigMapper;
import com.aierp.model.entity.OGoodsInventory;
import com.aierp.model.entity.OGoodsSku;
import com.aierp.model.entity.OOrder;
import com.aierp.model.entity.ShopRefund;
import com.aierp.model.entity.SysConfig;
import com.aierp.model.entity.SysMessage;
import com.aierp.model.vo.SalesDailyVo;
import com.aierp.service.ISysMessageService;
import com.aierp.service.OGoodsInventoryService;
import com.aierp.service.OGoodsSkuService;
import com.aierp.service.OOrderService;
import com.aierp.service.ShopRefundService;
import com.aierp.sse.SseService;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 消息中心定时扫描 + 失败推送重试。
 * <p>M-09 调度隔离与可靠性约定：</p>
 * <ul>
 *   <li>run / retryFailedNotify 绑定 longTaskScheduler 长任务池，不占用默认 taskScheduler 与 SSE 心跳池；</li>
 *   <li>LLM 巡检投递到有界 aiInspectionExecutor（ai-inspect-* 线程）异步执行，绝不使用 ForkJoinPool.commonPool，也不在调度线程上 get(60s)；</li>
 *   <li>多实例通过 RedisTaskLock 防并发重入，推送重试再叠加数据库原子 claimFailedNotify（status=3）双重保险；</li>
 *   <li>AI 预警按 metric 业务指纹（[AI:&lt;fingerprint&gt;]）去重，level 白名单 high/medium/low，title ≤ 200、content ≤ 2000；</li>
 *   <li>无启用外部推送渠道时标 notify_status=5（仅站内信），不假标成功 1、不进重试队列 2；重试满 5 次失败进死信 4。</li>
 * </ul>
 */
@Component
public class MessageScheduler {

    private static final Logger log = LoggerFactory.getLogger(MessageScheduler.class);

    private static final List<String> NEED_NOTIFY_TYPES = List.of("stock_low", "order_timeout", "ai_analysis");

    private static final String LOCK_INSPECT_KEY = "erp:lock:message-inspect";
    private static final String LOCK_RETRY_KEY = "erp:lock:message-retry";
    private static final String LOCK_AI_KEY = "erp:lock:ai-analysis";

    private static final int MAX_TITLE_LEN = 200;
    private static final int MAX_CONTENT_LEN = 2000;

    private final OOrderService orderService;
    private final OGoodsSkuService skuService;
    private final OGoodsInventoryService inventoryService;
    private final ShopRefundService refundService;
    private final ISysMessageService messageService;
    private final AiOrchestrationService orchestrationService;
    private final AiToolsetFactory toolsetFactory;
    private final NotifierService notifierService;
    private final SseService sseService;
    private final SysConfigMapper configMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedisTaskLock taskLock;
    private final ThreadPoolTaskExecutor aiInspectionExecutor;

    @Autowired
    public MessageScheduler(OOrderService orderService,
                            OGoodsSkuService skuService,
                            OGoodsInventoryService inventoryService,
                            ShopRefundService refundService,
                            ISysMessageService messageService,
                            AiOrchestrationService orchestrationService,
                            AiToolsetFactory toolsetFactory,
                            NotifierService notifierService,
                            SseService sseService,
                            SysConfigMapper configMapper,
                            StringRedisTemplate stringRedisTemplate,
                            RedisTaskLock taskLock,
                            @Qualifier("aiInspectionExecutor") ThreadPoolTaskExecutor aiInspectionExecutor) {
        this.orderService = orderService;
        this.skuService = skuService;
        this.inventoryService = inventoryService;
        this.refundService = refundService;
        this.messageService = messageService;
        this.orchestrationService = orchestrationService;
        this.toolsetFactory = toolsetFactory;
        this.notifierService = notifierService;
        this.sseService = sseService;
        this.configMapper = configMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.taskLock = taskLock;
        this.aiInspectionExecutor = aiInspectionExecutor;
    }

    /** 每 30 分钟扫描一次异常指标。 */
    @Scheduled(fixedRate = 1800000, scheduler = "longTaskScheduler")
    public void run() {
        String token = taskLock.tryLock(LOCK_INSPECT_KEY, Duration.ofMinutes(15));
        if (token == null) {
            log.debug("其他实例正在执行 30 分钟指标巡检（或获取分布式锁失败），本轮跳过");
            return;
        }
        try {
            checkSalesZero();
            checkShipPending();
            checkRefundExcess();
            checkStockLow();
            checkOrderTimeout();
            submitAiAnalysisAsync();
        } catch (Exception e) {
            log.warn("指标巡检执行异常: {}", e.getMessage(), e);
        } finally {
            taskLock.unlock(LOCK_INSPECT_KEY, token);
        }
    }

    /** 每 10 分钟重试失败的外部推送（仅在有外部渠道时外发；按行原子认领，最多 5 次，死信停止）。 */
    @Scheduled(fixedRate = 600000, scheduler = "longTaskScheduler")
    public void retryFailedNotify() {
        String token = taskLock.tryLock(LOCK_RETRY_KEY, Duration.ofMinutes(9));
        if (token == null) {
            log.debug("其他实例正在执行失败推送重试，本轮跳过");
            return;
        }
        try {
            if (!notifierService.hasEnabledChannels()) {
                log.debug("无启用外部推送渠道，跳过失败推送外发（站内信保留，不计重试次数）");
                return;
            }
            List<SysMessage> failed = messageService.getFailedNotify();
            int attempted = 0;
            int okCount = 0;
            for (SysMessage msg : failed) {
                if (!messageService.claimFailedNotify(msg.getId())) {
                    continue;
                }
                attempted++;
                boolean allOk = false;
                try {
                    allOk = notifierService.notifyAll(msg.getTitle(), msg.getContent());
                } catch (RuntimeException e) {
                    log.warn("失败重试外部推送异常 id={}: {}", msg.getId(), e.toString());
                }
                messageService.completeNotifyAttempt(msg.getId(), allOk);
                if (allOk) {
                    okCount++;
                }
            }
            if (attempted > 0) {
                log.info("失败推送重试完成：认领 {} 条，成功 {} 条", attempted, okCount);
            }
        } catch (Exception e) {
            log.warn("失败推送重试任务异常: {}", e.getMessage(), e);
        } finally {
            taskLock.unlock(LOCK_RETRY_KEY, token);
        }
    }

    private void checkSalesZero() {
        SalesDailyVo today = orderService.getTodaySalesDaily(0L);
        if (today != null && today.getAmount() != null && today.getAmount() > 0) return;
        save("sales_zero", "high", "今日销售额为零", "今日暂无销售额，请检查运营情况", "/sale/shop_order_list", "system");
    }

    private void checkShipPending() {
        Integer count = orderService.getWaitShipOrderAllCount(0L);
        if (count == null || count < configInt("alert.ship.pending.min", 50)) return;
        save("ship_pending", "medium", "发货积压提醒", "待发货订单" + count + "单，请尽快安排发货", "/sale/shop_order_list", "system");
    }

    private void checkRefundExcess() {
        LambdaQueryWrapper<ShopRefund> w = new LambdaQueryWrapper<>();
        w.ge(ShopRefund::getCreateOn, LocalDateTime.now().minusDays(30));
        long count = refundService.count(w);
        if (count < configInt("alert.refund.excess.min", 20)) return;
        save("refund_excess", "medium", "退款过多提醒", "近30天退款" + count + "单，请关注退款原因", "/sale/shop_refund", "system");
    }

    private void checkStockLow() {
        Map<String, Integer> availableBySku = new HashMap<>();
        List<OGoodsInventory> inventories = inventoryService.list(new LambdaQueryWrapper<OGoodsInventory>()
                .eq(OGoodsInventory::getIsDelete, 0));
        for (OGoodsInventory row : inventories) {
            if (row.getSkuId() == null) {
                continue;
            }
            int qty = row.getAvailableQuantity() == null ? 0 : row.getAvailableQuantity();
            availableBySku.merge(String.valueOf(row.getSkuId()), qty, Integer::sum);
        }
        int emitted = 0;
        List<OGoodsSku> skus = skuService.list(new LambdaQueryWrapper<OGoodsSku>().gt(OGoodsSku::getLowQty, 0));
        for (OGoodsSku sku : skus) {
            if (emitted >= configInt("alert.stock.max.per.run", 20)) {
                break;
            }
            int available = availableBySku.getOrDefault(sku.getId(), 0);
            if (!AlertRules.belowSafetyStock(sku.getLowQty(), available)) {
                continue;
            }
            String name = sku.getSkuName() == null || sku.getSkuName().isBlank() ? sku.getSkuCode() : sku.getSkuName();
            save("stock_low", "high", "库存不足: " + name,
                    "SKU " + sku.getSkuCode() + " 可用库存 " + available + "，预警线 " + sku.getLowQty(),
                    "/wms/goods_stock", "system");
            emitted++;
        }
    }

    private void checkOrderTimeout() {
        LocalDateTime deadline = LocalDateTime.now().minusHours(configInt("alert.ship.timeout.hours", AlertRules.SHIP_TIMEOUT_HOURS));
        long count = orderService.count(new LambdaQueryWrapper<OOrder>()
                .in(OOrder::getOrderStatus, 0, 1)
                .lt(OOrder::getCreateTime, deadline));
        if (count <= 0) {
            return;
        }
        save("order_timeout", "medium", "发货超时提醒",
                count + " 个订单超过 " + AlertRules.SHIP_TIMEOUT_HOURS + " 小时仍未发货",
                "/ship/manual_ship", "system");
    }

    private int configInt(String key, int fallback) {
        try {
            List<SysConfig> rows = configMapper.selectList(
                    new QueryWrapper<SysConfig>().eq("config_key", key).last("LIMIT 1"));
            SysConfig c = (rows == null || rows.isEmpty()) ? null : rows.get(0);
            if (c != null && c.getConfigValue() != null) {
                return Integer.parseInt(c.getConfigValue().trim());
            }
        } catch (Exception ignored) {
            // 配置缺失或格式异常时使用默认阈值
        }
        return fallback;
    }


    private void submitAiAnalysisAsync() {
        try {
            aiInspectionExecutor.execute(this::runAiInspectionSafely);
        } catch (RuntimeException e) {
            log.warn("AI 巡检任务投递有界执行器被拒绝（队列饱和或关闭中），本轮跳过: {}", e.getMessage());
        }
    }

    private void runAiInspectionSafely() {
        String aiToken = taskLock.tryLock(LOCK_AI_KEY, Duration.ofMinutes(10));
        if (aiToken == null) {
            return;
        }
        try {
            if (orchestrationService.getDefaultConfig() == null) {
                return;
            }
            checkAiAnalysis();
        } catch (Exception e) {
            log.warn("AI 消息检查失败: {}", e.getMessage());
        } finally {
            taskLock.unlock(LOCK_AI_KEY, aiToken);
        }
    }

    private void checkAiAnalysis() throws Exception {
        var tools = toolsetFactory.forScope(ToolDataScope.ALL);
        ChatClient cc = orchestrationService.buildDefaultChatClient(tools.refundTools(), tools.inventoryTools());
        String prompt = """
                你是电商运营监控助手，请查询数据检查是否存在异常：
                如果有异常，按以下格式返回JSON数组，没有则返回[]：
                [{"type":"ai_analysis","level":"high","metric":"refund_rate","title":"异常标题","content":"异常描述"}]
                要求：
                1. level 只能是 high、medium、low；
                2. metric 是稳定的英文业务指标标识（如 refund_rate、sales_zero、stock_low、order_timeout），同一类异常每次必须使用同一个 metric；
                3. title 不超过 60 字，content 不超过 500 字；
                4. 只返回JSON数组，不要其他文字。
                """;

        // 直接在当前 aiInspectionExecutor 有界工作线程（ai-inspect-*）执行，不占 ForkJoinPool.commonPool，也不阻塞调度线程
        String content = cc.prompt().user(prompt).call().content();
        if (content == null || content.isBlank()) {
            return;
        }
        String json = content.trim();
        if (json.startsWith("```")) {
            int nl = json.indexOf('\n');
            int endFence = json.lastIndexOf("```");
            if (nl > 0 && endFence > nl) {
                json = json.substring(nl + 1, endFence).trim();
            }
        }
        int start = json.indexOf('[');
        int end = json.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return;
        }
        json = json.substring(start, end + 1);

        JSONArray arr = JSON.parseArray(json);
        Set<String> emittedFingerprints = new HashSet<>();
        LocalDateTime since = LocalDateTime.now().minusHours(AlertRules.DEDUP_HOURS);
        for (int i = 0; i < arr.size(); i++) {
            JSONObject item = arr.getJSONObject(i);
            if (item == null) {
                continue;
            }
            String rawTitle = item.getString("title");
            String fp = normalizeFingerprint(item.getString("metric"), rawTitle);
            if (!emittedFingerprints.add(fp)) {
                continue; // 同轮同业务指标去重
            }
            String cleanTitle = safeTitle(rawTitle, "AI 经营异常预警");
            String prefix = "[AI:" + fp + "] ";
            String fullTitle = truncate(prefix + cleanTitle, MAX_TITLE_LEN);
            String fullContent = truncate(safeContent(item.getString("content")), MAX_CONTENT_LEN);
            String level = normalizeLevel(item.getString("level"));
            save("ai_analysis", level, fullTitle, fullContent, "", "ai", fp, since);
        }
    }

    private void save(String type, String level, String title, String content, String link, String source) {
        save(type, level, title, content, link, source, null, LocalDateTime.now().minusHours(AlertRules.DEDUP_HOURS));
    }

    private void save(String type, String level, String title, String content, String link, String source,
                      String aiFingerprint, LocalDateTime since) {
        String safeT = truncate(safeTitle(title, "系统预警"), MAX_TITLE_LEN);
        String safeC = truncate(safeContent(content), MAX_CONTENT_LEN);
        String safeLevel = normalizeLevel(level);
        String safeType = (type == null || type.isBlank()) ? "ai_analysis" : truncate(type.trim(), 50);

        if (aiFingerprint != null) {
            if (messageService.existsRecentAiFingerprint(aiFingerprint, since)) {
                return;
            }
        } else if (messageService.existsRecent(safeType, safeT, since)) {
            return;
        }

        SysMessage m = new SysMessage();
        m.setType(safeType);
        m.setLevel(safeLevel);
        m.setTitle(safeT);
        m.setContent(safeC);
        m.setLink(link == null ? "" : link);
        m.setSource(source == null ? "sys" : source);
        m.setIsRead(0);
        boolean needNotify = "high".equals(safeLevel) || NEED_NOTIFY_TYPES.contains(safeType);
        m.setNeedNotify(needNotify ? 1 : 0);
        m.setNotifyStatus(0);
        m.setNotifyRetryCount(0);
        m.setCreatedTime(LocalDateTime.now());
        messageService.save(m);

        if (needNotify) {
            if (!notifierService.hasEnabledChannels()) {
                // 无启用外部渠道：仅站内信，状态 5（不假装成功 1、不进重试队列 2）
                m.setNotifyStatus(5);
                messageService.save(m);
            } else {
                m.setNotifyStatus(3);
                messageService.save(m);
                boolean allOk = false;
                try {
                    allOk = notifierService.notifyAll(safeT, safeC);
                } catch (RuntimeException e) {
                    log.warn("外部推送异常: {}", e.toString());
                }
                messageService.completeNotifyAttempt(m.getId(), allOk);
                m.setNotifyStatus(allOk ? 1 : 2);
            }
        }

        Map<String, Object> sseData = new LinkedHashMap<>();
        sseData.put("type", m.getType());
        sseData.put("level", m.getLevel());
        sseData.put("title", m.getTitle());
        sseData.put("id", m.getId());
        try {
            sseService.broadcastMessage("message", sseData);
        } catch (RuntimeException e) {
            log.warn("SSE 广播预警消息失败: {}", e.toString());
        }
    }

    private static String normalizeLevel(String level) {
        if (level == null) {
            return "medium";
        }
        String l = level.trim().toLowerCase();
        if ("high".equals(l) || "medium".equals(l) || "low".equals(l)) {
            return l;
        }
        return "medium";
    }

    private static String normalizeFingerprint(String metric, String rawTitle) {
        if (metric != null) {
            String m = metric.trim().toLowerCase().replaceAll("[^a-z0-9_\\-]", "_");
            if (m.length() > 32) {
                m = m.substring(0, 32);
            }
            m = m.replaceAll("^_+|_+$", "");
            if (!m.isEmpty()) {
                return m;
            }
        }
        String fallback = rawTitle == null ? "general" : rawTitle.trim().replaceAll("\\d+", "").replaceAll("\\s+", "");
        if (fallback.isEmpty()) {
            fallback = "general";
        }
        return "t_" + Integer.toHexString(fallback.hashCode());
    }

    private static String safeTitle(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String oneLine = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return oneLine.isEmpty() ? fallback : oneLine;
    }

    private static String safeContent(String raw) {
        return raw == null ? "" : raw;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        if (s.length() <= maxLen) {
            return s;
        }
        int cut = maxLen;
        if (cut > 0 && Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        return s.substring(0, cut);
    }
}
