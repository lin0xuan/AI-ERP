package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterService;
import com.alibaba.fastjson2.JSON;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主动经营分析的只读 AI 工具（每轮对话按当前用户权限实例化，权限在请求线程捕获，不从模型推断）。
 * 三个工具都只读：读取已生成简报、计算归因、计算补货预测，不会触发写操作或业务单据。
 */
public class InsightTools {
    private final InsightBriefService briefService;
    private final AttributionService attributionService;
    private final ReplenishmentForecastService forecastService;
    private final boolean allowed;
    private final Clock clock;

    public InsightTools(InsightBriefService briefService, AttributionService attributionService,
                        ReplenishmentForecastService forecastService, boolean allowed, Clock clock) {
        this.briefService = briefService;
        this.attributionService = attributionService;
        this.forecastService = forecastService;
        this.allowed = allowed;
        this.clock = clock;
    }

    @Tool(description = "读取已生成的每日经营简报（核心指标：支付金额、成功退款、净销售额、订单数、客单价、退款率及日环比/近7日对比、店铺Top与变化、规则异常、归因结论、库存风险、行动建议、AI叙事）。用于“昨天的经营简报”“最近一份经营简报”等问题。只读，不触发生成；尚未生成时如实说明并提示可在经营简报页面生成或改用 getBusinessInsights。")
    public String getBusinessBrief(
            @ToolParam(description = "简报日期，YYYY-MM-DD；留空表示读取最近一份已生成简报", required = false) String date,
            @ToolParam(description = "统一店铺编码，可传空字符串表示全域", required = false) String shop) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        try {
            LocalDate target = parseOptional(date);
            Map<String, Object> brief = briefService.get(target, shop, null);
            if (brief == null) {
                return "尚未生成" + (target == null ? "任何" : " " + target + " 的") + "经营简报；可在经营简报页面点击生成，或使用 getBusinessInsights 查询规则洞察。";
            }
            return JSON.toJSONString(brief);
        } catch (DateTimeParseException ex) {
            return "简报不可用：日期格式应为 YYYY-MM-DD。";
        } catch (IllegalArgumentException ex) {
            return "简报不可用：" + ex.getMessage();
        }
    }

    @Tool(description = "对指定日期的净销售额变化或退款异常做确定性归因：把 Δ净销售额 严格拆为 Δ支付金额 − Δ成功退款，给出按店铺、按 SKU（按明细 sale_price×quantity 权重分摊订单实付与退款，仅用于归因排序）、退款结构（量效应/分母效应）的驱动与结论。用于“为什么净销售额下降/上升”“主要是哪个店铺或商品导致的”“退款影响多大”。type 可选 NET_SALES_DROP、REFUND_RATE_HIGH、NET_SALES_NEGATIVE、NET_SALES_CHANGE（默认）。")
    public String getBusinessAttribution(
            @ToolParam(description = "归因日期，YYYY-MM-DD；留空表示昨日", required = false) String date,
            @ToolParam(description = "归因类型：NET_SALES_DROP / REFUND_RATE_HIGH / NET_SALES_NEGATIVE / NET_SALES_CHANGE，默认 NET_SALES_CHANGE", required = false) String type,
            @ToolParam(description = "统一店铺编码，可传空字符串表示全域", required = false) String shop) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        try {
            LocalDate target = parseOptional(date);
            if (target == null) target = LocalDate.now(clock.withZone(DataCenterService.ZONE)).minusDays(1);
            Map<String, Object> full = attributionService.attribute(target, target, type, shop, null);
            Map<String, Object> light = new LinkedHashMap<>();
            for (String key : List.of("batchId", "metricVersion", "timezone", "currency", "type", "from", "to",
                    "previousFrom", "previousTo", "shop", "allocation", "current", "previous", "delta",
                    "noSignificantDriver", "conclusion", "drivers", "refundStructure", "caveats")) {
                light.put(key, full.get(key));
            }
            return JSON.toJSONString(light);
        } catch (DateTimeParseException ex) {
            return "归因不可用：日期格式应为 YYYY-MM-DD。";
        } catch (IllegalArgumentException ex) {
            return "归因不可用：" + ex.getMessage();
        }
    }

    @Tool(description = "基于数据中台已发布快照（经营分析口径）计算库存预警与补货预测：每个有销量的 SKU 的可用库存、近 N 天日均销量、预计可售天数、风险等级（HIGH/WARN/OVERSTOCK/OK）、建议补货量（优先读取 ef_reorder 规则的交期/箱规/最小起订量）。仅用于用户明确询问“缺货/积压风险、风险等级、预计可售几天、建议补多少”的预测分析；若用户只是笼统要“补货建议/哪些库存需要补货”，应改用 getReplenishmentSuggestions。只读，不创建采购单也不修改库存。")
    public String getReplenishmentForecast(
            @ToolParam(description = "统计窗口天数，默认 7，最大 90", required = false) Integer windowDays,
            @ToolParam(description = "只查看某个 SKU 时传入 SKU 编码；留空返回全部有销量 SKU", required = false) String sku,
            @ToolParam(description = "返回条数上限，默认 10，最大 50", required = false) Integer limit,
            @ToolParam(description = "统一店铺编码，可传空字符串表示全域", required = false) String shop) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        try {
            Map<String, Object> full = forecastService.forecast(windowDays, shop, null, null);
            List<Map<String, Object>> rows = maps(full.get("rows"));
            if (sku != null && !sku.isBlank()) {
                String target = sku.trim();
                List<Map<String, Object>> filtered = new ArrayList<>();
                for (Map<String, Object> row : rows) {
                    if (target.equalsIgnoreCase(String.valueOf(row.get("skuCode")))) filtered.add(row);
                }
                rows = filtered;
            }
            int max = limit == null || limit <= 0 ? 10 : Math.min(limit, 50);
            List<Map<String, Object>> limited = rows.size() <= max ? rows : new ArrayList<>(rows.subList(0, max));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("batchId", full.get("batchId"));
            out.put("metricVersion", full.get("metricVersion"));
            out.put("from", full.get("from"));
            out.put("to", full.get("to"));
            out.put("windowDays", full.get("windowDays"));
            out.put("shop", full.get("shop"));
            out.put("inTransitAvailable", full.get("inTransitAvailable"));
            out.put("inTransitStatus", full.get("inTransitStatus"));
            out.put("inTransitMissingSources", full.get("inTransitMissingSources"));
            out.put("total", rows.size());
            out.put("rows", limited);
            out.put("summary", full.get("summary"));
            out.put("notes", full.get("notes"));
            return JSON.toJSONString(out);
        } catch (IllegalArgumentException ex) {
            return "补货预测不可用：" + ex.getMessage();
        }
    }

    private static LocalDate parseOptional(String date) {
        if (date == null || date.isBlank()) return null;
        return LocalDate.parse(date.trim());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) if (item instanceof Map<?, ?> map) out.add((Map<String, Object>) map);
        }
        return out;
    }
}