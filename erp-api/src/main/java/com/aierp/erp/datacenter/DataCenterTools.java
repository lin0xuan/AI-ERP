package com.aierp.erp.datacenter;

import com.alibaba.fastjson2.JSON;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import java.time.LocalDate;

/** Per-turn instance: permission captured on authenticated request thread, never inferred from the model. */
public class DataCenterTools {
    private final DataCenterService service;
    private final DataCenterAnalyticsService analytics;
    private final boolean allowed;

    public DataCenterTools(DataCenterService service, DataCenterAnalyticsService analytics, boolean allowed) {
        this.service = service;
        this.analytics = analytics;
        this.allowed = allowed;
    }

    @Tool(description="查询与数据中台看板完全相同的支付金额、成功退款、净销售额、库存和采购指标。销售汇总必须使用本工具，不要对截断的订单列表求和。返回口径、快照批次和质量缺口。")
    public String getDataCenterMetrics(
            @ToolParam(description="起始日期，YYYY-MM-DD") String from,
            @ToolParam(description="结束日期，YYYY-MM-DD，包含当日") String to,
            @ToolParam(description="统一店铺编码，可传空字符串查询全域", required=false) String shop,
            @ToolParam(description="看板快照batchId；为空时读取最新成功快照", required=false) String batch) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        if (from == null || to == null) return "指标不可用：请提供起止日期 YYYY-MM-DD。";
        try {
            return JSON.toJSONString(service.metrics(LocalDate.parse(from), LocalDate.parse(to), shop, batch));
        } catch (java.time.DateTimeException | IllegalArgumentException ex) {
            return "指标不可用：" + ex.getMessage();
        }
    }

    @Tool(description="按日/周/月查询数据中台经营指标时间序列，并与上一个等长周期对比（支付金额、成功退款、净销售额、支付订单数、采购订单金额、退款率、客单价及变化额/变化率）。用于趋势分析、环比/时间对比、哪天上涨或下降、生成折线图；不是经营汇总主工具，直接汇总仍用 getDataCenterMetrics。")
    public String getDataCenterTrend(
            @ToolParam(description="起始日期，YYYY-MM-DD") String from,
            @ToolParam(description="结束日期，YYYY-MM-DD，包含当日") String to,
            @ToolParam(description="趋势粒度：day / week / month，默认 day", required=false) String granularity,
            @ToolParam(description="统一店铺编码，可传空字符串查询全域", required=false) String shop,
            @ToolParam(description="看板快照 batchId；为空时读取最新成功快照", required=false) String batch) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        if (from == null || to == null) return "指标不可用：请提供起止日期 YYYY-MM-DD。";
        try {
            return JSON.toJSONString(analytics.trend(LocalDate.parse(from), LocalDate.parse(to), granularity, shop, batch));
        } catch (java.time.DateTimeException | IllegalArgumentException ex) {
            return "指标不可用：" + ex.getMessage();
        }
    }

    @Tool(description="按统一店铺维度拆解并排序数据中台经营指标（支付金额、成功退款、净销售额、支付订单数、退款率、客单价）。用于“哪个店铺净销售额最高/退款最多/订单最多”等排名问题；只支持 dimension=shop，排序字段可选 netSales、paidAmount、refundAmount、paidOrders、refundRate、avgOrderValue；不包含利润或毛利。")
    public String getDataCenterBreakdown(
            @ToolParam(description="起始日期，YYYY-MM-DD") String from,
            @ToolParam(description="结束日期，YYYY-MM-DD，包含当日") String to,
            @ToolParam(description="拆解维度，目前仅支持 shop，默认 shop", required=false) String dimension,
            @ToolParam(description="排序指标：netSales / paidAmount / refundAmount / paidOrders / refundRate / avgOrderValue，默认 netSales", required=false) String sortBy,
            @ToolParam(description="返回排名条数，默认 10，最多 50", required=false) Integer limit,
            @ToolParam(description="统一店铺编码，可传空字符串查询全域", required=false) String shop,
            @ToolParam(description="看板快照 batchId；为空时读取最新成功快照", required=false) String batch) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        if (from == null || to == null) return "指标不可用：请提供起止日期 YYYY-MM-DD。";
        try {
            return JSON.toJSONString(analytics.breakdown(LocalDate.parse(from), LocalDate.parse(to), dimension, sortBy,
                    limit == null ? 10 : limit, shop, batch));
        } catch (java.time.DateTimeException | IllegalArgumentException ex) {
            return "指标不可用：" + ex.getMessage();
        }
    }

    @Tool(description="生成数据中台经营洞察：基于日趋势规则识别异常（净销售额为负、退款率偏高、净销售额环比明显下降），按近区间日均销量和快照可用库存计算 SKU 缺货/积压天数风险，并给出可执行经营建议与店铺排名。用于异常识别、经营建议、库存风险、每日经营简报；建议由规则引擎确定性生成，不包含利润/毛利、成本归因或未来预测。")
    public String getBusinessInsights(
            @ToolParam(description="起始日期，YYYY-MM-DD") String from,
            @ToolParam(description="结束日期，YYYY-MM-DD，包含当日") String to,
            @ToolParam(description="统一店铺编码，可传空字符串查询全域", required=false) String shop,
            @ToolParam(description="看板快照 batchId；为空时读取最新成功快照", required=false) String batch) {
        if (!allowed) return "没有全域数据中台读取权限，请管理员授权 data:center:read。";
        if (from == null || to == null) return "指标不可用：请提供起止日期 YYYY-MM-DD。";
        try {
            return JSON.toJSONString(analytics.insights(LocalDate.parse(from), LocalDate.parse(to), shop, batch));
        } catch (java.time.DateTimeException | IllegalArgumentException ex) {
            return "指标不可用：" + ex.getMessage();
        }
    }
}