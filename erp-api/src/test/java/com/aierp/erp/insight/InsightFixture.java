package com.aierp.erp.insight;

import com.aierp.erp.datacenter.DataCenterAnalyticsService;
import com.aierp.erp.datacenter.DataCenterService;
import com.aierp.erp.datacenter.DataSources;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * H2（MySQL 模式）测试夹具：建表、写入两天的订单/退款/明细/库存，并发布快照。
 *
 * 演示场景（DAY2 = 2026-11-21，基期 DAY1 = 2026-11-20）：
 * - DAY1：店铺1 支付 100 元（SKU-A 2 件 + SKU-B 1 件），店铺2 支付 50 元（SKU-C 5 件）；净销售额 150 元
 * - DAY2：店铺1 支付 60 元（SKU-A/SKU-B 各 1 件）+ 退款 40 元，店铺2 支付 40 元（SKU-C 4 件）；净销售额 60 元
 *   → Δ净销售额 = -90 元 = Δ支付(-50) − Δ退款(+40)，退款率 40%（HIGH）
 * - 库存：SKU-A 可用 1 件（HIGH 缺货）、SKU-B 1000 件（OVERSTOCK）、SKU-C 20 件（OK）
 */
class InsightFixture {
    static final LocalDate DAY1 = LocalDate.of(2026, 11, 20);
    static final LocalDate DAY2 = LocalDate.of(2026, 11, 21);
    static final LocalDate DAY3 = LocalDate.of(2026, 11, 22);
    static final long T0 = DAY1.atStartOfDay(DataCenterService.ZONE).toEpochSecond();

    JdbcTemplate jdbc;
    DataCenterService service;
    DataCenterAnalyticsService analytics;
    InsightStore store;
    InsightSettings settings;
    Clock clock;
    ReplenishmentForecastService forecast;
    AttributionService attribution;
    BusinessBriefService briefService;
    DecisionService decisions;

    InsightFixture() {
        this(DAY3, 9);
    }

    InsightFixture(LocalDate today, int hour) {
        this.clock = Clock.fixed(today.atTime(LocalTime.of(hour, 30)).atZone(DataCenterService.ZONE).toInstant(), DataCenterService.ZONE);
        String url = System.getenv("DATA_CENTER_TEST_JDBC_URL");
        if (url != null && !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/datacenter_test[a-zA-Z0-9_]*.*"))
            throw new IllegalStateException("测试仅允许独立 datacenter_test 数据库");
        var ds = new DriverManagerDataSource(url == null
                ? "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1" : url, "root",
                url == null ? "" : System.getenv().getOrDefault("DATA_CENTER_TEST_JDBC_PASSWORD", ""));
        jdbc = new JdbcTemplate(ds);
        if (url != null) {
            for (var source : DataSources.ALL) jdbc.execute("DROP TABLE IF EXISTS " + source.table());
            for (String table : List.of("dc_issue", "dc_fact", "dc_job", "dc_mapping_history", "dc_mapping", "dc_state",
                    "insight_brief", "insight_alert_log", "insight_decision", "ef_reorder", "ef_document", "erp_purchase_order_item"))
                jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        service = new DataCenterService(jdbc, new DataSourceTransactionManager(ds));
        service.initialize();
        analytics = new DataCenterAnalyticsService(jdbc, service);
        for (var source : DataSources.ALL) {
            var cols = Arrays.stream(source.columns().split(","))
                    .map(c -> c.equals("id") ? "id BIGINT PRIMARY KEY" : c + " VARCHAR(200)").toList();
            jdbc.execute("CREATE TABLE " + source.table() + "(" + String.join(",", cols) + ")");
        }
        store = new InsightStore(jdbc, true);
        store.initialize();
        settings = InsightSettings.defaults();
        forecast = new ReplenishmentForecastService(jdbc, service, settings, clock);
        attribution = new AttributionService(jdbc, service);
        briefService = new BusinessBriefService(service, analytics, forecast, clock);
        decisions = new DecisionService(jdbc, store, service, forecast, settings, clock);
    }

    void order(long id, long shop, String key, long cents, long time) {
        jdbc.update("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(?,1,?,1,?,?,3,?)",
                id, shop, key, time, cents);
    }

    void refund(long id, long shop, String after, String orderKey, long cents, int status) {
        jdbc.update("INSERT INTO oms_shop_refund(id,merchant_id,shop_id,shop_type,after_id,order_id,refund_status,refund_amount) VALUES(?,1,?,1,?,?,?,?)",
                id, shop, after, orderKey, status, cents);
    }

    void item(long id, long shop, String orderKey, String sku, long qty, String salePrice) {
        jdbc.update("INSERT INTO oms_shop_order_item(id,merchant_id,shop_id,shop_type,order_id,sku_code,quantity,sale_price) VALUES(?,1,?,1,?,?,?,?)",
                id, shop, orderKey, sku, qty, salePrice);
    }

    void stock(long id, long shop, String sku, long available) {
        jdbc.update("INSERT INTO o_goods_inventory(id,merchant_id,shop_id,goods_id,goods_num,sku_id,sku_code,warehouse_id,quantity,locked_quantity,available_quantity,is_delete) "
                + "VALUES(?,1,?,9,'G-9',10,?,1,?,0,?,0)", id, shop, sku, available, available);
    }

    void purchase(long id, long shop, String number, long time, String amount) {
        jdbc.update("INSERT INTO erp_purchase_order(id,merchant_id,shop_id,order_num,order_time,order_amount,status) VALUES(?,1,?,?,?,?,1)",
                id, shop, number, time, amount);
    }

    String sync(boolean full) {
        var job = service.synchronize(1, full);
        assertEquals("SUCCESS", job.get("status"), job.toString());
        return String.valueOf(job.get("id"));
    }

    String seedMain() {
        long day1 = T0 + 3600;
        long day2 = T0 + 86400 + 3600;
        order(1, 1, "A", 10000, day1);
        item(1, 1, "A", "SKU-A", 2, "30.00");
        item(2, 1, "A", "SKU-B", 1, "40.00");
        order(2, 2, "B", 5000, day1 + 60);
        item(3, 2, "B", "SKU-C", 5, "10.00");
        order(3, 1, "C", 6000, day2);
        item(4, 1, "C", "SKU-A", 1, "30.00");
        item(5, 1, "C", "SKU-B", 1, "30.00");
        refund(1, 1, "RC", "C", 4000, 3);
        order(4, 2, "D", 4000, day2 + 60);
        item(6, 2, "D", "SKU-C", 4, "10.00");
        stock(1, 1, "SKU-A", 1);
        stock(2, 1, "SKU-B", 1000);
        stock(3, 2, "SKU-C", 20);
        purchase(1, 1, "P1", day2 + 100, "50.00");
        return sync(false);
    }

    /** 追加"动作后"数据：DAY3 店铺1 支付 200 元（SKU-A 3 件 + SKU-B 1 件），SKU-A 库存补到 30 件，并全量同步新批次。 */
    String seedAfterRecovery() {
        long day3 = T0 + 2 * 86400 + 3600;
        order(5, 1, "E", 20000, day3);
        item(7, 1, "E", "SKU-A", 3, "30.00");
        item(8, 1, "E", "SKU-B", 1, "110.00");
        jdbc.update("UPDATE o_goods_inventory SET quantity=30, available_quantity=30 WHERE id=1");
        return sync(true);
    }
}