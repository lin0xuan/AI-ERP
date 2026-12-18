package com.aierp.erp.datacenter;

import com.alibaba.fastjson2.JSON;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DataCenterServiceTest {
    JdbcTemplate jdbc;
    DataCenterService service;
    DataCenterAnalyticsService analytics;
    static final LocalDate DAY=LocalDate.of(2026,11,21);
    static final long TIME=DAY.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
    @BeforeEach void setup() {
        String url=System.getenv("DATA_CENTER_TEST_JDBC_URL");
        if(url!=null && !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/datacenter_test[a-zA-Z0-9_]*.*"))
            throw new IllegalStateException("测试仅允许独立 datacenter_test 数据库");
        var ds=new DriverManagerDataSource(url==null?"jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1":url,"root","");
        jdbc=new JdbcTemplate(ds);
        if(url!=null) {
            for(var source:DataSources.ALL) jdbc.execute("DROP TABLE IF EXISTS "+source.table());
            for(String table:List.of("dc_watermark","dc_issue","dc_fact","dc_job","dc_mapping_history","dc_mapping","dc_state")) jdbc.execute("DROP TABLE IF EXISTS "+table);
        }
        service=new DataCenterService(jdbc,new DataSourceTransactionManager(ds));service.initialize();service.initialize();
        analytics=new DataCenterAnalyticsService(jdbc,service);
        for(var source:DataSources.ALL) {
            var cols=Arrays.stream(source.columns().split(",")).map(c->switch(c) {
                case "id" -> "id BIGINT PRIMARY KEY";
                case "update_on","update_time" -> c+" TIMESTAMP NULL";
                case "pay_time","order_time","merchant_id","shop_id","shop_type","refund_status","order_status","payment_amount","refund_amount" -> c+" BIGINT";
                case "order_amount" -> "order_amount DECIMAL(14,2)";
                default -> c+" VARCHAR(200)";
            }).toList();
            jdbc.execute("CREATE TABLE "+source.table()+"("+String.join(",",cols)+")");
        }
    }
    void order(long id,long shop,String key,long cents,long time) {
        jdbc.update("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(?,1,?,1,?,?,3,?)",id,shop,key,time,cents);
    }
    void refund(long id,long shop,String key,String order,long cents,int status) {
        jdbc.update("INSERT INTO oms_shop_refund(id,merchant_id,shop_id,shop_type,after_id,order_id,refund_status,refund_amount) VALUES(?,1,?,1,?,?,?,?)",id,shop,key,order,status,cents);
    }
    String sync() {
        var job=service.synchronize(1);assertEquals("SUCCESS",job.get("status"),job.toString());return job.get("id").toString();
    }
    Map<String,Object> metrics(String batch) {return service.metrics(DAY,DAY,null,batch);}
    void amount(String expected,Object actual) {assertEquals(0,new BigDecimal(expected).compareTo(new BigDecimal(actual.toString())));}
    @Test void partialRefundsAndShopNamespacesHaveExactMoneyAndShanghaiBoundaries() {
        order(1,1,"same",10001,TIME);order(2,2,"same",20000,TIME+86399);
        order(3,1,"outside",99999,TIME-1);order(4,1,"tomorrow",99999,TIME+86400);
        refund(1,1,"r1","same",2000,3);refund(2,1,"pending","same",5000,2);
        refund(3,2,"r1","same",3000,3);
        String batch=sync();var result=metrics(batch);
        amount("300.01",result.get("paidAmount"));amount("50",result.get("refundAmount"));amount("250.01",result.get("netSales"));
        amount("80.01",service.metrics(DAY,DAY,"1:1",batch).get("netSales"));
    }
    @Test void repeatedSyncDoesNotDoubleCountAndOldSnapshotsRemainStable() {
        order(1,1,"a",10000,TIME);String old=sync();sync();amount("100",metrics(null).get("netSales"));
        refund(1,1,"r","a",4000,3);sync();amount("60",metrics(null).get("netSales"));amount("100",metrics(old).get("netSales"));
        // 增量同步按变更水位识别新增/更新，硬删除需由全量对账发现并重新发布快照
        jdbc.update("DELETE FROM oms_shop_refund");
        var reconcile=service.synchronize(1,true);assertEquals("SUCCESS",reconcile.get("status"));
        assertEquals("FULL",reconcile.get("mode"));amount("100",metrics(null).get("netSales"));
    }
    @Test void incrementalSyncRecomputesLateRefundCohortAndKeepsOtherPartitionsReused() {
        LocalDate day2=DAY.plusDays(1); long time2=day2.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        order(1,1,"a",10000,TIME);order(2,1,"b",20000,time2);
        // 首轮全量：两笔订单分别属于两个支付日
        String first=sync();assertEquals("FULL",jdbc.queryForMap("SELECT mode FROM dc_job WHERE id=?",first).get("mode"));
        // 次日才到达的成功退款，归属原订单支付日 DAY；另一个支付日不受影响
        refund(1,1,"late","a",4000,3);
        var late=service.synchronize(1);assertEquals("SUCCESS",late.get("status"),late.toString());
        assertEquals("INCREMENTAL",late.get("mode"));assertEquals(first,late.get("parent_batch_id"));
        assertTrue(((Number)late.get("changed_rows")).longValue()>=2);
        assertEquals(1L,((Number)late.get("reused_rows")).longValue());
        assertTrue(late.get("changed_partitions").toString().contains("refund:"+DAY));
        amount("60",metrics(null).get("netSales"));amount("200",service.metrics(day2,day2,null,null).get("netSales"));
        amount("100",metrics(first).get("netSales"));
        // 已存在退款单从“待退款”变为“成功退款”只有 update_on 变更，也必须在增量中被重算
        refund(2,1,"pending-update","b",3000,2);
        sync();amount("200",service.metrics(day2,day2,null,null).get("netSales"));
        jdbc.update("UPDATE oms_shop_refund SET refund_status=3, update_on=TIMESTAMP '2026-12-18 10:00:00' WHERE id=2");
        var updated=service.synchronize(1);assertEquals("INCREMENTAL",updated.get("mode"),updated.toString());
        amount("170",service.metrics(day2,day2,null,null).get("netSales"));
        amount("60",metrics(null).get("netSales"));
    }
    @Test void mappingChangeForcesFullReconcileBeforePublishing() {
        order(1,1,"a",10000,TIME);sync();
        service.saveMapping(new DataCenterService.Mapping("shop","1:1","SHOP-A","统一店铺"),8);
        var job=service.synchronize(1);
        assertEquals("SUCCESS",job.get("status"),job.toString());
        assertEquals("FULL",job.get("mode"));
        amount("100",service.metrics(DAY,DAY,"SHOP-A",null).get("netSales"));
    }
    @Test void incrementalSyncPersistsSourceWatermarks() {
        long fixed=Instant.parse("2026-12-18T03:00:00Z").toEpochMilli();
        order(1,1,"a",10000,TIME);sync();
        assertEquals(1L,jdbc.queryForObject("SELECT last_source_id FROM dc_watermark WHERE source_kind='order'",Long.class));
        long before=jdbc.queryForObject("SELECT last_updated_at FROM dc_watermark WHERE source_kind='order'",Long.class);
        jdbc.update("UPDATE oms_shop_order SET payment_amount=12000, update_on=? WHERE id=1",new Timestamp(fixed));
        var job=service.synchronize(1);assertEquals("INCREMENTAL",job.get("mode"),job.toString());
        amount("120",metrics(null).get("netSales"));
        long after=jdbc.queryForObject("SELECT last_updated_at FROM dc_watermark WHERE source_kind='order'",Long.class);
        assertTrue(after>before);
        assertEquals(fixed,after);
    }
    @Test void orphanRefundAndItemRelinkOnOrderArrivalWithoutPrimaryKeyConflict() {
        refund(1,1,"r-orphan","late-order",2000,3);
        jdbc.update("INSERT INTO oms_shop_order_item(id,merchant_id,shop_id,shop_type,order_id,sku_id,product_id,sku_code,quantity) VALUES(1,1,1,1,'late-order','psku','p1','SKU-1',1)");
        String first=sync();
        assertEquals(1L,issueCount(first,"ORPHAN_REFUND"));
        assertEquals(1L,issueCount(first,"ORPHAN_ITEM"));
        assertEquals("0",fact(first,"refund",1,"eligible"));
        // 无变化增量：关系规则重新计算后，孤立退款的异常不能消失
        var second=service.synchronize(1);
        assertEquals("SUCCESS",second.get("status"),second.toString());
        assertEquals("INCREMENTAL",second.get("mode"));
        String secondBatch=second.get("id").toString();
        assertEquals(1L,issueCount(secondBatch,"ORPHAN_REFUND"));
        assertEquals(1L,issueCount(secondBatch,"ORPHAN_ITEM"));
        assertEquals("0",fact(secondBatch,"refund",1,"eligible"));
        // 订单到达：旧快照 refund:unparented / item:unparented 应被纳入重算，不能复制后主键冲突
        order(1,1,"late-order",10000,TIME);
        var third=service.synchronize(1);
        assertEquals("SUCCESS",third.get("status"),third.toString());
        assertEquals("INCREMENTAL",third.get("mode"));
        String batch=third.get("id").toString();
        amount("80",metrics(batch).get("netSales"));
        assertEquals("refund:"+DAY,fact(batch,"refund",1,"partition_key"));
        assertEquals("item:"+DAY,fact(batch,"item",1,"partition_key"));
        assertEquals("1",fact(batch,"refund",1,"eligible"));
        assertEquals("1",fact(batch,"refund",1,"source_eligible"));
        assertEquals(0L,issueCount(batch,"ORPHAN_REFUND"));
        assertEquals(0L,issueCount(batch,"ORPHAN_ITEM"));
        assertSnapshotParity(batch,DAY,DAY);
    }
    @Test void resolvingDuplicateBusinessKeyRestoresQuarantinedOrderViaFullFallback() {
        LocalDate day2=DAY.plusDays(1); long time2=day2.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        order(1,1,"dup",10000,TIME);order(2,1,"dup",10000,time2);
        String first=sync();
        amount("0",service.metrics(DAY,day2,null,first).get("netSales"));
        assertEquals(2L,issueCount(first,"DUPLICATE_KEY"));
        // 修正第二笔业务键；父快照曾存在重复键，按策略回退全量重建
        jdbc.update("UPDATE oms_shop_order SET order_id='fixed', update_on=? WHERE id=2",new Timestamp(Instant.parse("2026-12-18T04:00:00Z").toEpochMilli()));
        var job=service.synchronize(1);
        assertEquals("SUCCESS",job.get("status"),job.toString());
        assertEquals("FULL",job.get("mode"));
        String batch=job.get("id").toString();
        amount("100",service.metrics(DAY,DAY,null,batch).get("netSales"));
        amount("100",service.metrics(day2,day2,null,batch).get("netSales"));
        amount("200",service.metrics(DAY,day2,null,batch).get("netSales"));
        assertEquals(0L,issueCount(batch,"DUPLICATE_KEY"));
        assertEquals("1",fact(batch,"order",1,"eligible"));
        assertEquals("1",fact(batch,"order",2,"eligible"));
        assertSnapshotParity(batch,DAY,day2);
    }
    @Test void crossDayDuplicateKeyCorrectionKeepsRefundAttachedToOriginalOrder() {
        LocalDate day2=DAY.plusDays(1); long time2=day2.atStartOfDay(DataCenterService.ZONE).toEpochSecond();
        order(1,1,"A",10000,TIME);order(2,1,"A",10000,time2);
        refund(1,1,"r1","A",2000,3);
        String first=sync();
        assertEquals(2L,issueCount(first,"DUPLICATE_KEY"));
        assertEquals(1L,issueCount(first,"ORPHAN_REFUND"));
        // 跨日重复订单修正第二笔业务键：关联退款应回到第一天订单，而不是随第二天重算丢失
        jdbc.update("UPDATE oms_shop_order SET order_id='B', update_on=? WHERE id=2",new Timestamp(Instant.parse("2026-12-18T04:00:00Z").toEpochMilli()));
        var job=service.synchronize(1);
        assertEquals("SUCCESS",job.get("status"),job.toString());
        assertEquals("FULL",job.get("mode"));
        String batch=job.get("id").toString();
        assertEquals(3L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_fact WHERE batch_id=?",Long.class,batch));
        amount("80",service.metrics(DAY,DAY,null,batch).get("netSales"));
        amount("100",service.metrics(day2,day2,null,batch).get("netSales"));
        assertEquals("refund:"+DAY,fact(batch,"refund",1,"partition_key"));
        assertEquals("1",fact(batch,"refund",1,"eligible"));
        assertEquals(0L,issueCount(batch,"DUPLICATE_KEY"));
        assertEquals(0L,issueCount(batch,"ORPHAN_REFUND"));
        assertSnapshotParity(batch,DAY,day2);
    }
    @Test void sameDayDuplicateOrderArrivalForcesFullAndDoesNotMultiplyRefund() {
        order(1,1,"A",10000,TIME);
        refund(1,1,"r1","A",2000,3);
        String first=sync();
        amount("80",service.metrics(DAY,DAY,null,first).get("netSales"));
        // 同一天新增另一笔业务键相同的订单 A，源表重复键触发全量回退，避免子记录 JOIN 放大
        order(2,1,"A",10000,TIME);
        var job=service.synchronize(1);
        assertEquals("SUCCESS",job.get("status"),job.toString());
        assertEquals("FULL",job.get("mode"));
        String batch=job.get("id").toString();
        assertEquals(3L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_fact WHERE batch_id=?",Long.class,batch));
        assertEquals(2L,issueCount(batch,"DUPLICATE_KEY"));
        assertEquals(1L,issueCount(batch,"ORPHAN_REFUND"));
        amount("0",service.metrics(DAY,DAY,null,batch).get("netSales"));
        assertEquals("0",fact(batch,"order",1,"eligible"));
        assertEquals("0",fact(batch,"order",2,"eligible"));
        assertEquals("0",fact(batch,"refund",1,"eligible"));
        assertSnapshotParity(batch,DAY,DAY);
    }
    @Test void updateMillisUsesFixedShanghaiTimestampsUnderUtcAndShanghaiDefaults() {
        long fixed=Instant.parse("2026-12-18T03:00:00Z").toEpochMilli();
        Runnable assertions=()->{
            assertEquals(fixed,DataCenterService.updateMillis(LocalDateTime.of(2026,12,18,11,0)));
            assertEquals(fixed,DataCenterService.updateMillis("2026-12-18 11:00:00"));
            assertEquals(fixed,DataCenterService.updateMillis("2026-12-18T11:00:00"));
            assertEquals(fixed,DataCenterService.updateMillis("2026-12-18T03:00:00Z"));
            assertEquals(fixed,DataCenterService.updateMillis("2026-12-18T11:00:00+08:00"));
            assertEquals(fixed,DataCenterService.updateMillis(fixed/1000));
            assertEquals(fixed,DataCenterService.updateMillis(String.valueOf(fixed/1000)));
        };
        withDefaultTimeZone("UTC",assertions);
        withDefaultTimeZone("Asia/Shanghai",assertions);
    }
    @Test void watermarkAndShanghaiDayBoundariesAreStableUnderUtcDefault() {
        withDefaultTimeZone("UTC",this::assertWatermarkAndShanghaiBoundaries);
    }
    @Test void watermarkAndShanghaiDayBoundariesAreStableUnderShanghaiDefault() {
        withDefaultTimeZone("Asia/Shanghai",this::assertWatermarkAndShanghaiBoundaries);
    }
    void assertWatermarkAndShanghaiBoundaries() {
        long fixed=Instant.parse("2026-12-18T03:00:00Z").toEpochMilli();
        order(1,1,"inside-start",10000,TIME);order(2,1,"inside-end",20000,TIME+86399);
        order(3,1,"outside-before",5000,TIME-1);order(4,1,"outside-after",7000,TIME+86400);
        jdbc.update("UPDATE oms_shop_order SET update_on=? WHERE id=2",new Timestamp(fixed));
        String batch=sync();
        amount("300",metrics(batch).get("netSales"));
        assertEquals(fixed,jdbc.queryForObject("SELECT last_updated_at FROM dc_watermark WHERE source_kind='order'",Long.class));
    }
    void withDefaultTimeZone(String zone,Runnable action) {
        TimeZone original=TimeZone.getDefault();
        try {TimeZone.setDefault(TimeZone.getTimeZone(zone));action.run();}
        finally {TimeZone.setDefault(original);}
    }
    void assertSnapshotParity(String incrementalBatch,LocalDate from,LocalDate to) {
        var full=service.synchronize(1,true);
        assertEquals("SUCCESS",full.get("status"),full.toString());
        String fullBatch=full.get("id").toString();
        assertEquals(factSnapshot(fullBatch),factSnapshot(incrementalBatch));
        assertEquals(issueSnapshot(fullBatch),issueSnapshot(incrementalBatch));
        var incMetrics=service.metrics(from,to,null,incrementalBatch);
        var fullMetrics=service.metrics(from,to,null,fullBatch);
        for(String key:List.of("paidOrders","paidAmount","refundAmount","netSales","availableStock","purchaseAmount","excludedRows"))
            assertEquals(0,new BigDecimal(String.valueOf(fullMetrics.get(key))).compareTo(new BigDecimal(String.valueOf(incMetrics.get(key)))),key);
    }
    List<String> factSnapshot(String batch) {
        return jdbc.queryForList("SELECT kind,source_id,source_key,parent_key,shop_code,sku_code,product_code,warehouse_code,supplier_code,event_time,amount_minor,quantity,source_eligible,eligible,partition_key FROM dc_fact WHERE batch_id=? ORDER BY kind,source_id",batch)
                .stream().map(row->String.join("|",String.valueOf(row.get("kind")),String.valueOf(row.get("source_id")),String.valueOf(row.get("source_key")),String.valueOf(row.get("parent_key")),String.valueOf(row.get("shop_code")),String.valueOf(row.get("sku_code")),String.valueOf(row.get("product_code")),String.valueOf(row.get("warehouse_code")),String.valueOf(row.get("supplier_code")),String.valueOf(row.get("event_time")),String.valueOf(row.get("amount_minor")),String.valueOf(row.get("quantity")),String.valueOf(row.get("source_eligible")),String.valueOf(row.get("eligible")),String.valueOf(row.get("partition_key")))).toList();
    }
    List<String> issueSnapshot(String batch) {
        return jdbc.queryForList("SELECT kind,source_id,rule_code,severity,partition_key FROM dc_issue WHERE batch_id=? ORDER BY kind,source_id,rule_code,partition_key",batch)
                .stream().map(row->String.join("|",String.valueOf(row.get("kind")),String.valueOf(row.get("source_id")),String.valueOf(row.get("rule_code")),String.valueOf(row.get("severity")),String.valueOf(row.get("partition_key")))).toList();
    }
    long issueCount(String batch,String rule) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE batch_id=? AND rule_code=?",Long.class,batch,rule);
    }
    @Test void duplicatesAndOrphansAreQuarantinedInsteadOfChoosingArbitraryRecord() {
        order(1,1,"a",10000,TIME);order(2,1,"a",10000,TIME);
        refund(1,1,"r","a",4000,3);refund(2,1,"r2","missing",1000,3);
        String batch=sync();amount("0",metrics(batch).get("netSales"));
        assertEquals(4L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE severity='ERROR'",Long.class));
    }
    @Test void failedRefreshPreservesPublishedSnapshotAndRecordsFailure() {
        order(1,1,"a",10000,TIME);String old=sync();jdbc.execute("DROP TABLE erp_purchase_order");
        var failed=service.synchronize(1);assertEquals("FAILED",failed.get("status"));
        assertEquals(old,service.publishedBatch(null));amount("100",metrics(null).get("netSales"));
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_fact WHERE batch_id=?",Long.class,failed.get("id")));
    }
    @Test void mappingChangesOnlyAffectNewSnapshotsAndAreAudited() {
        order(1,1,"a",10000,TIME);String old=sync();
        service.saveMapping(new DataCenterService.Mapping("shop","1:1","SHOP-A","统一店铺"),8);
        String current=sync();amount("100",service.metrics(DAY,DAY,"SHOP-A",current).get("netSales"));
        amount("0",service.metrics(DAY,DAY,"SHOP-A",old).get("netSales"));
        assertEquals(8L,jdbc.queryForObject("SELECT actor_id FROM dc_mapping_history",Long.class));
        assertThrows(IllegalArgumentException.class,()->service.saveMapping(new DataCenterService.Mapping("sql","a","b","c"),8));
    }
    @Test void inventorySnapshotAndPurchaseAmountsUseDifferentTimeAndUnits() {
        jdbc.update("INSERT INTO o_goods_inventory(id,merchant_id,shop_id,sku_id,warehouse_id,quantity,locked_quantity,available_quantity,is_delete) VALUES(1,1,1,10,1,15,3,12,0)");
        jdbc.update("INSERT INTO erp_purchase_order(id,merchant_id,shop_id,order_num,order_time,order_amount,status) VALUES(1,1,1,'p',?,'123.45',1)",TIME);
        var result=metrics(sync());amount("12",result.get("availableStock"));amount("123.45",result.get("purchaseAmount"));
        amount("12",service.metrics(DAY.minusDays(1),DAY.minusDays(1),null,null).get("availableStock"));
    }
    @Test void malformedDatesAmountsAndUnpaidOrdersCannotPolluteMetrics() {
        order(1,1,"negative",-1,TIME);order(2,1,"millis",12345,TIME*1000);order(3,1,"unpaid",10000,0);
        jdbc.update("UPDATE oms_shop_order SET order_status=21 WHERE id=3");
        amount("123.45",metrics(sync()).get("netSales"));
        assertThrows(IllegalArgumentException.class,()->service.metrics(DAY,DAY.minusDays(1),null,null));
        assertThrows(IllegalArgumentException.class,()->service.rows("order; DROP TABLE dc_fact",null,1,20,false));
    }
    @Test void aiToolReturnsTheSameSnapshotAndCannotBypassPermission() {
        order(1,1,"a",10001,TIME);String batch=sync();
        var tool=new DataCenterTools(service,analytics,true);
        var answer=JSON.parseObject(tool.getDataCenterMetrics(DAY.toString(),DAY.toString(),null,batch));
        amount(metrics(batch).get("netSales").toString(),answer.get("netSales"));assertEquals(batch,answer.get("batchId"));
        assertTrue(new DataCenterTools(service,analytics,false).getDataCenterMetrics(null,null,null,null).contains("没有"));
        assertFalse(DataCenterAccess.allowed("read"));
        jdbc.update("UPDATE dc_job SET metric_version='unknown-version' WHERE id=?",batch);
        assertThrows(IllegalArgumentException.class,()->metrics(batch));
    }
    @Test void lineageContainsOnlySelectedBusinessFieldsAndExactSourceIdentity() {
        order(1,1,"a",10000,TIME);String batch=sync();
        var trace=service.lineage("order",1,batch);assertEquals("oms_shop_order",trace.get("sourceTable"));
        assertFalse(JSON.toJSONString(trace).contains("receiver_phone"));
        assertThrows(IllegalArgumentException.class,()->service.lineage("order",999,batch));
    }
    @Test void crossBorderAndMissingIdentityCannotBeAggregatedAsCny() {
        order(1,1,"usd",10000,TIME);order(2,1,"missing",10000,TIME);
        jdbc.update("UPDATE oms_shop_order SET shop_type=800 WHERE id=1");
        jdbc.update("UPDATE oms_shop_order SET merchant_id=NULL WHERE id=2");
        amount("0",metrics(sync()).get("netSales"));
        assertEquals(2L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE severity='ERROR'",Long.class));
    }
    @Test void readerCannotManageOrRunSyncAndAnonymousCannotRead() {
        var controller=new DataCenterController(service,analytics);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,controller::catalog);
        var user=new com.aierp.security.LoginUser(42L,1L,new com.aierp.model.entity.SysUser(),Set.of("data:center:read"));
        var auth=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user,null,List.of());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            assertDoesNotThrow(controller::catalog);
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->controller.sync(null));
            assertThrows(org.springframework.security.access.AccessDeniedException.class,()->controller.mapping(new DataCenterService.Mapping("shop","a","b","c")));
        } finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }
    @Test void batchingDoesNotTruncateAtOldAiLimit() {
        List<Object[]> rows=new ArrayList<>();
        for(int i=1;i<=2001;i++) rows.add(new Object[]{i,"order-"+i,TIME});
        jdbc.batchUpdate("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(?,1,1,1,?,?,3,101)",rows);
        var result=metrics(sync());amount("2021.01",result.get("paidAmount"));
        assertEquals(2001L,((Number)result.get("paidOrders")).longValue());
    }
    @Test void duplicateRefundsDoNotDoubleDeductAndOverRefundIsVisible() {
        order(1,1,"a",10000,TIME);
        refund(1,1,"duplicate","a",2000,3);refund(2,1,"duplicate","a",2000,3);
        refund(3,1,"valid","a",12000,3);
        var result=metrics(sync());amount("-20",result.get("netSales"));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE rule_code='REFUND_EXCEEDS_PAYMENT'",Long.class));
    }
    @Test void unpaidVoidsStayOutOfMetricsWithoutQualityErrors() {
        order(1,1,"paid",10000,TIME);
        order(2,1,"paid-cancel",5000,TIME);
        jdbc.update("UPDATE oms_shop_order SET order_status=11 WHERE id=2");
        for(int[] sample:new int[][]{{3,0},{4,11},{5,13},{6,21},{7,22},{8,29}})
            jdbc.update("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(?,1,1,1,?,NULL,?,100)",sample[0],"void-"+sample[0],sample[1]);
        jdbc.update("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(10,1,1,1,'zero-pay',0,11,100)");
        jdbc.update("INSERT INTO oms_shop_order(id,merchant_id,shop_id,shop_type,order_id,pay_time,order_status,payment_amount) VALUES(9,1,1,1,'broken',NULL,1,100)");
        String batch=sync();
        amount("150",metrics(batch).get("paidAmount"));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE severity='ERROR'",Long.class));
        assertEquals("INVALID_VALUE",jdbc.queryForObject("SELECT rule_code FROM dc_issue WHERE source_id=9",String.class));
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE source_id IN (3,4,5,6,7,8,10)",Long.class));
    }
    @Test void itemsFollowPlatformOrderAndErpSkuCode() {
        order(1,1,"A",10000,TIME);
        jdbc.update("INSERT INTO o_goods_inventory(id,merchant_id,shop_id,goods_id,goods_num,sku_id,sku_code,warehouse_id,quantity,locked_quantity,available_quantity,is_delete) VALUES(1,1,1,9,'G-9',10,'SKU-1',1,5,0,5,0)");
        jdbc.update("INSERT INTO o_goods_inventory(id,merchant_id,shop_id,goods_id,goods_num,sku_id,sku_code,warehouse_id,quantity,locked_quantity,available_quantity,is_delete) VALUES(2,1,1,9,'G-9',77,'AAA',1,1,0,1,0)");
        jdbc.update("INSERT INTO o_goods_inventory(id,merchant_id,shop_id,goods_id,goods_num,sku_id,sku_code,warehouse_id,quantity,locked_quantity,available_quantity,is_delete) VALUES(3,1,1,9,'G-9',77,'BBB',1,1,0,1,0)");
        service.saveMapping(new DataCenterService.Mapping("sku","1:1:1:mapped","MANUAL","手工规格"),8);
        insertItem(1,"A","psku","SKU-1","10","9");
        insertItem(2,"MISSING","x",null,"0","0");
        insertItem(3,"","y",null,"0","0");
        insertItem(4,"A","mapped","RAW","0","0");
        insertItem(5,"A","only-erp",null,"10","9");
        insertItem(6,"A","conflict",null,"77","9");
        String batch=sync();
        assertEquals("1:1:1:A",fact(batch,"item",1,"parent_key"));
        assertEquals("SKU-1",fact(batch,"item",1,"sku_code"));
        assertEquals("G-9",fact(batch,"item",1,"product_code"));
        assertEquals("SKU-1",fact(batch,"inventory",1,"sku_code"));
        assertEquals("G-9",fact(batch,"inventory",1,"product_code"));
        assertEquals("MANUAL",fact(batch,"item",4,"sku_code"));
        assertEquals("SKU-1",fact(batch,"item",5,"sku_code"));
        assertEquals("1:1:1:conflict",fact(batch,"item",6,"sku_code"));
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE kind='item' AND source_id=1",Long.class));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE kind='item' AND source_id=2 AND rule_code='ORPHAN_ITEM'",Long.class));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE kind='item' AND source_id=2 AND rule_code='UNMAPPED_SKU'",Long.class));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE kind='item' AND source_id=3 AND rule_code='MISSING_ORDER_NO'",Long.class));
        assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE kind='item' AND source_id=3 AND rule_code='ORPHAN_ITEM'",Long.class));
        assertEquals(1L,jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE kind='item' AND source_id=6 AND rule_code='UNMAPPED_SKU'",Long.class));
        assertTrue(JSON.toJSONString(service.lineage("item",1,batch).get("parent")).contains("1:1:1:A"));
        assertTrue(JSON.toJSONString(service.lineage("order",1,batch).get("related")).contains("SKU-1"));
    }
    @Test void numberAndDecimalTolerateMysqlTinyIntAsBoolean() {
        // MySQL Connector/J 默认把 TINYINT(1)（is_delete/status）映射为 Boolean，同步时不能按字符串解析失败
        assertEquals(0L, DataCenterService.number(Map.of("v", Boolean.FALSE), "v"));
        assertEquals(1L, DataCenterService.number(Map.of("v", Boolean.TRUE), "v"));
        assertEquals(0L, DataCenterService.number(Map.of(), "v"));
        assertEquals(125L, DataCenterService.number(Map.of("v", new BigDecimal("125.00")), "v"));
        assertEquals(42L, DataCenterService.number(Map.of("v", 42), "v"));
        assertEquals(BigDecimal.ONE, DataCenterService.decimal(Boolean.TRUE));
    }
    void insertItem(long id,String orderId,String skuId,String skuCode,String erpSku,String erpGoods) {
        jdbc.update("INSERT INTO oms_shop_order_item(id,merchant_id,shop_id,shop_type,order_id,sku_id,product_id,sku_code,erp_goods_id,erp_goods_sku_id,quantity) VALUES(?,1,1,1,?,?,?,?,?,?,1)",
                id,orderId,skuId,"p"+id,skuCode,erpGoods,erpSku);
    }
    String fact(String batch,String kind,long id,String column) {
        return jdbc.queryForObject("SELECT "+column+" FROM dc_fact WHERE batch_id=? AND kind=? AND source_id=?",String.class,batch,kind,id);
    }
}
