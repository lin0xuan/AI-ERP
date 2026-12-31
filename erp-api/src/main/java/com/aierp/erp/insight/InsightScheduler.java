package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;

/**
 * 主动经营分析的定时任务：默认每天 08:30（Asia/Shanghai）为"昨日"生成全域经营简报，
 * 随后把超期未处理建议置为 EXPIRED，并对到期建议做效果回看。
 * 幂等由服务层保证（简报唯一键、建议键唯一、预警去重表），应用重启或任务重复触发都不会重复生成/推送。
 */
@Component
public class InsightScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(InsightScheduler.class);

    private final InsightBriefService briefService;
    private final DecisionService decisionService;
    private final InsightSettings settings;
    private final Clock clock;
    private final boolean enabled;

    public InsightScheduler(InsightBriefService briefService, DecisionService decisionService, InsightSettings settings,
                            Clock clock, @Value("${insight.scheduler.enabled:true}") boolean enabled) {
        this.briefService = briefService;
        this.decisionService = decisionService;
        this.settings = settings;
        this.clock = clock;
        this.enabled = enabled;
    }

    @Scheduled(cron = "${insight.brief.cron:0 30 8 * * *}", zone = "Asia/Shanghai", scheduler = "longTaskScheduler")
    public void scheduledDailyBrief() {
        if (!enabled) return;
        LocalDate today = LocalDate.now(clock.withZone(DataCenterService.ZONE));
        runForDate(today);
    }

    /** 以指定"今天"执行一轮任务，便于测试与手工补跑。 */
    public Map<String, Object> runForDate(LocalDate today) {
        LocalDate target = today.minusDays(1);
        String briefStatus = "SKIPPED";
        String briefMessage = null;
        if (!settings.briefEnabled()) {
            briefMessage = "简报开关已关闭（insight.brief.enabled=false）";
        } else {
            try {
                Map<String, Object> result = briefService.generate(target, "", null);
                if (Boolean.TRUE.equals(result.get("generated"))) briefStatus = "GENERATED";
                else if (Boolean.FALSE.equals(result.get("generated"))) briefStatus = "EXISTS";
                else if (result.get("status") != null) briefStatus = String.valueOf(result.get("status"));
                else briefStatus = "EXISTS";
                LOG.info("每日经营简报任务完成 date={} status={} generated={}", target, briefStatus, result.get("generated"));
            } catch (IllegalArgumentException ex) {
                briefMessage = ex.getMessage();
                LOG.warn("每日经营简报跳过 date={}：{}", target, ex.getMessage());
            } catch (RuntimeException ex) {
                briefStatus = "FAILED";
                briefMessage = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                LOG.error("每日经营简报失败 date={}", target, ex);
            }
        }
        int expired = 0;
        Map<String, Object> review = Map.of();
        try {
            expired = decisionService.expireOpen(today);
        } catch (RuntimeException ex) {
            LOG.warn("决策建议过期处理失败：{}", ex.getMessage());
        }
        try {
            review = decisionService.reviewDue(today, false);
        } catch (RuntimeException ex) {
            LOG.warn("决策效果回看失败：{}", ex.getMessage());
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("date", target.toString());
        out.put("briefStatus", briefStatus);
        out.put("briefMessage", briefMessage);
        out.put("expired", expired);
        out.put("review", review);
        return out;
    }
}