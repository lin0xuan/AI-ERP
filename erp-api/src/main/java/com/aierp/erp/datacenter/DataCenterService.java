package com.aierp.erp.datacenter;

import com.alibaba.fastjson2.JSON;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

@Service
public class DataCenterService {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Logger LOGGER = LoggerFactory.getLogger(DataCenterService.class);
    public static final String VERSION = "payment-cohort-v1";
    /** 快照事实口径版本，与指标口径解耦：修复库存编码补齐、商品明细订单关联或订单业务键精确比较后递增，旧快照仍可查询但不可作为增量父快照。 */
    private static final int SNAPSHOT_VERSION = 2;
    /** 升级补齐的必需列：启动时逐列校验，仍缺失则启动失败，避免运行期同步才报错。 */
    private static final List<String[]> REQUIRED_COLUMNS = List.of(
            new String[]{"dc_job", "mode", "VARCHAR(16) NOT NULL DEFAULT 'FULL'"},
            new String[]{"dc_job", "parent_batch_id", "VARCHAR(36)"},
            new String[]{"dc_job", "changed_rows", "BIGINT NOT NULL DEFAULT 0"},
            new String[]{"dc_job", "reused_rows", "BIGINT NOT NULL DEFAULT 0"},
            new String[]{"dc_job", "changed_partitions", "TEXT"},
            new String[]{"dc_job", "snapshot_version", "INT NOT NULL DEFAULT 1"},
            new String[]{"dc_fact", "partition_key", "VARCHAR(80) NOT NULL DEFAULT ''"},
            new String[]{"dc_fact", "source_eligible", "INT NULL"},
            new String[]{"dc_issue", "partition_key", "VARCHAR(80) NOT NULL DEFAULT ''"});
    /** 0新订单 11已取消 13已关闭 21待付款 22锁定 29删除。无支付时间时不是已支付事实。21始终不计入。 */
    private static final Set<Long> UNPAID_STATUSES = Set.of(0L, 11L, 13L, 21L, 22L, 29L);
    /** 跨事实关系规则在每次发布前全量重算，不随未变分区复制。 */
    private static final Set<String> RELATION_RULES = Set.of("DUPLICATE_KEY", "ORPHAN_REFUND", "REFUND_EXCEEDS_PAYMENT", "ORPHAN_ITEM");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    @Value("${data-center.initialize-schema:true}") private boolean initializeSchema = true;
    @Value("${data-center.incremental-overlap-seconds:300}") private long overlapSeconds = 300;

    public DataCenterService(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(300);
    }
    @PostConstruct public void initialize() {
        if (initializeSchema) {
            new ResourceDatabasePopulator(new ClassPathResource("db/data-center.sql"))
                    .execute(Objects.requireNonNull(jdbc.getDataSource()));
            ensureColumns();
        }
    }
    /** 已有库升级：幂等补齐增量所需列；新库由 data-center.sql 一次建好。 */
    private void ensureColumns() {
        // 标识符大小写规则是实例级配置，单次初始化内复用，避免每个必需列的每次检查都重复查询。
        IdentifierCase rules = currentIdentifierCase();
        for (String[] column : REQUIRED_COLUMNS) addColumnIfMissing(column[0], column[1], column[2], rules);
        try { jdbc.execute("CREATE INDEX dc_fact_partition ON dc_fact(batch_id,partition_key)"); }
        catch (RuntimeException ignored) { /* 索引已存在或DDL权限受限；不影响正确性 */ }
        List<String> missing = new ArrayList<>();
        for (String[] column : REQUIRED_COLUMNS) {
            if (!columnExists(column[0], column[1], rules)) missing.add(column[0] + "." + column[1]);
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("数据中台表结构缺少同步必需列：" + String.join(", ", missing));
        }
    }
    private IdentifierCase currentIdentifierCase() {
        return Objects.requireNonNull(jdbc.execute((ConnectionCallback<IdentifierCase>) connection ->
                identifierCase(connection, connection.getMetaData())));
    }
    private void addColumnIfMissing(String table, String column, String ddl, IdentifierCase rules) {
        try {
            if (!columnExists(table, column, rules)) jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + ddl);
        } catch (RuntimeException ex) {
            LOGGER.warn("数据中台表结构补齐失败 {}.{}: {}", table, column, ex.getClass().getSimpleName());
        }
    }
    private record IdentifierCase(boolean tableCaseSensitive, boolean columnCaseSensitive) { }
    /** MySQL 表名与库名由 lower_case_table_names 决定大小写规则（0 区分，1/2 不区分），列名始终不区分；其他数据库按 JDBC 元数据规则。 */
    private static IdentifierCase identifierCase(Connection connection, DatabaseMetaData meta) throws java.sql.SQLException {
        String product = meta.getDatabaseProductName();
        String name = product == null ? "" : product.toLowerCase(Locale.ROOT);
        if (name.contains("mysql") || name.contains("mariadb")) {
            try (var statement = connection.createStatement();
                 var rs = statement.executeQuery("SELECT @@lower_case_table_names")) {
                return new IdentifierCase(rs.next() && rs.getInt(1) == 0, false);
            }
        }
        boolean caseSensitive = meta.supportsMixedCaseIdentifiers();
        return new IdentifierCase(caseSensitive, caseSensitive);
    }
    private static boolean nameMatches(String actual, String expected, boolean caseSensitive) {
        return caseSensitive ? expected.equals(actual) : expected.equalsIgnoreCase(actual);
    }
    /** 只在当前连接的 catalog/schema 内匹配，并按数据库标识符大小写规则精确核对表名与列名，避免其他数据库或仅大小写不同的同名表/列造成漏补。 */
    private boolean columnExists(String table, String column, IdentifierCase rules) {
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            DatabaseMetaData meta = connection.getMetaData();
            String catalog = connection.getCatalog();
            String schema;
            try { schema = connection.getSchema(); }
            catch (java.sql.SQLException ignored) { schema = null; }
            for (String t : caseVariants(table)) {
                for (String c : caseVariants(column)) {
                    try (var rs = meta.getColumns(catalog, schema, t, c)) {
                        while (rs.next()) {
                            if (!nameMatches(rs.getString("TABLE_NAME"), table, rules.tableCaseSensitive())) continue;
                            if (!nameMatches(rs.getString("COLUMN_NAME"), column, rules.columnCaseSensitive())) continue;
                            String rowCatalog = rs.getString("TABLE_CAT");
                            String rowSchema = rs.getString("TABLE_SCHEM");
                            if (catalog != null && rowCatalog != null && !nameMatches(rowCatalog, catalog, rules.tableCaseSensitive())) continue;
                            if (schema != null && rowSchema != null && !nameMatches(rowSchema, schema, rules.tableCaseSensitive())) continue;
                            return true;
                        }
                    }
                }
            }
            return false;
        }));
    }
    private static List<String> caseVariants(String name) {
        return new ArrayList<>(new LinkedHashSet<>(List.of(name, name.toUpperCase(Locale.ROOT), name.toLowerCase(Locale.ROOT))));
    }
    private volatile Boolean binaryKeyComparison;
    /** MySQL/MariaDB 字符列默认排序规则（如 utf8mb4_general_ci）不区分大小写且忽略尾随空格，业务键必须按二进制字节精确比较。 */
    private boolean usesBinaryKeyComparison() {
        Boolean value = binaryKeyComparison;
        if (value == null) {
            value = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
                String product = connection.getMetaData().getDatabaseProductName();
                String name = product == null ? "" : product.toLowerCase(Locale.ROOT);
                return name.contains("mysql") || name.contains("mariadb");
            }));
            binaryKeyComparison = value;
        }
        return value;
    }
    /** 业务键精确等值条件（列与列）：普通等值用于索引定位（字符排序规则下是二进制相等的超集），二进制条件负责最终精确判断。与参数比较请使用 {@link #exactKeyParam}。 */
    public String exactKeyEquals(String left, String right) {
        if (!usesBinaryKeyComparison()) return left + "=" + right;
        return "(" + left + "=" + right + " AND CONVERT(" + left + " USING binary)=CONVERT(" + right + " USING binary))";
    }
    /** 业务键精确等值条件（列与参数）：普通等值走索引，二进制条件精确校验；按占位符数量向 args 追加绑定值。 */
    private String exactKeyParam(String column, Object value, List<Object> args) {
        args.add(value);
        if (!usesBinaryKeyComparison()) return column + "=?";
        args.add(value);
        return "(" + column + "=? AND CONVERT(" + column + " USING binary)=CONVERT(? USING binary))";
    }
    /** 业务键精确分组表达式，与 exactKeyEquals 保持同一比较语义。 */
    String exactKeyGroup(String expression) {
        return usesBinaryKeyComparison() ? "CONVERT(" + expression + " USING binary)" : expression;
    }
    public List<Map<String,Object>> jobs() {
        return jdbc.queryForList("SELECT * FROM dc_job ORDER BY started_at DESC LIMIT 50");
    }
    public List<Map<String,Object>> mappings() {
        return jdbc.queryForList("SELECT * FROM dc_mapping ORDER BY entity_type,source_key LIMIT 1000");
    }
    public record Mapping(String entityType, String sourceKey, String canonicalCode, String displayName) {}
    public void saveMapping(Mapping m, long actor) {
        if (m == null || !Set.of("product","sku","shop","warehouse","supplier").contains(m.entityType()))
            throw new IllegalArgumentException("主数据类型无效");
        checkText(m.sourceKey(),180); checkText(m.canonicalCode(),100); checkText(m.displayName(),150);
        tx.executeWithoutResult(status -> {
            long version = number(jdbc.queryForMap("SELECT mapping_version FROM dc_state WHERE id=1 FOR UPDATE"),"mapping_version") + 1;
            int changed = jdbc.update("UPDATE dc_mapping SET canonical_code=?,display_name=?,version=?,updated_at=?,actor_id=? WHERE entity_type=? AND source_key=?",
                    m.canonicalCode(),m.displayName(),version,now(),actor,m.entityType(),m.sourceKey());
            if (changed == 0) jdbc.update("INSERT INTO dc_mapping VALUES(?,?,?,?,?,?,?)",
                    m.entityType(),m.sourceKey(),m.canonicalCode(),m.displayName(),version,now(),actor);
            jdbc.update("INSERT INTO dc_mapping_history VALUES(?,?,?,?,?,?,?)",version,m.entityType(),m.sourceKey(),m.canonicalCode(),m.displayName(),now(),actor);
            jdbc.update("UPDATE dc_state SET mapping_version=? WHERE id=1",version);
        });
    }
    private static void checkText(String s,int max) {
        if(s == null || s.isBlank() || s.length()>max || !s.equals(s.trim())) throw new IllegalArgumentException("字段不能为空、超长或含首尾空格");
    }
    /** 默认增量同步；首次、映射变化或无可用父快照时自动回退为全量对账。 */
    public Map<String,Object> synchronize(long actor) { return synchronize(actor, false); }
    /** full=true 强制全量对账，可发现源记录硬删除并重新应用全部映射。 */
    public Map<String,Object> synchronize(long actor, boolean full) {
        String batch = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO dc_job(id,status,started_at,actor_id,metric_version,snapshot_version,mode) VALUES(?,'RUNNING',?,?,?,?,?)",
                batch,now(),actor,VERSION,SNAPSHOT_VERSION,full?"FULL":"INCREMENTAL");
        try {
            tx.executeWithoutResult(status -> {
                var state = jdbc.queryForMap("SELECT * FROM dc_state WHERE id=1 FOR UPDATE");
                String parent = state.get("batch_id")==null ? null : blankToNull(state.get("batch_id").toString());
                if (!full && parent != null && parentUsableForIncremental(parent, state)) {
                    doIncremental(batch, parent, state);
                } else {
                    doFull(batch, state);
                }
            });
        } catch (RuntimeException ex) {
            // 对外只返回脱敏后的简要原因，完整堆栈留在服务端日志里便于排查
            LOGGER.warn("数据中台同步失败 batch={}", batch, ex);
            // Do not return database URLs, SQL or credentials from driver exception messages.
            jdbc.update("UPDATE dc_job SET status='FAILED',finished_at=?,error_message=? WHERE id=?",now(),
                    "同步失败（"+ex.getClass().getSimpleName()+"）；检查源表结构、数据库连接及超时，修复后可重试。旧快照仍可用。",batch);
        }
        return jdbc.queryForMap("SELECT * FROM dc_job WHERE id=?",batch);
    }
    private boolean parentUsableForIncremental(String parent, Map<String,Object> state) {
        var jobs = jdbc.queryForList("SELECT status,mapping_version,metric_version,snapshot_version FROM dc_job WHERE id=?", parent);
        if (jobs.isEmpty()) return false;
        var job = jobs.get(0);
        if (!"SUCCESS".equals(text(job,"status")) || !VERSION.equals(text(job,"metric_version"))
                || number(job,"mapping_version") != number(state,"mapping_version")) return false;
        // 旧版本快照可能含错误的库存编码或订单关联（metric_version 相同），升级后首次同步强制全量重建基线。
        if (number(job,"snapshot_version") != SNAPSHOT_VERSION) return false;
        // 旧版本发布的事实没有分区键，需要先做一次全量建立分区基线。
        if (jdbc.queryForObject("SELECT COUNT(*) FROM dc_fact WHERE batch_id=? AND (partition_key IS NULL OR partition_key='')", Long.class, parent) != 0) return false;
        // 旧快照没有源级有效性列，无法区分源数据无效与关系规则隔离；先全量重建基线。
        return jdbc.queryForObject("SELECT COUNT(*) FROM dc_fact WHERE batch_id=? AND source_eligible IS NULL", Long.class, parent) == 0;
    }
    private void doFull(String batch, Map<String,Object> state) {
        jdbc.update("UPDATE dc_job SET mode='FULL',parent_batch_id=NULL,changed_partitions=? WHERE id=?", "FULL", batch);
        Map<String,String> mapping = loadMapping();
        Map<String,String> erpSkuCodes = new HashMap<>();
        Map<String,String> erpProductCodes = new HashMap<>();
        loadErpCodes(erpSkuCodes, erpProductCodes);
        Map<String,String> orderDays = new HashMap<>();
        Map<String,Marks> marks = loadMarks();
        long changed = 0;
        for (var source : DataSources.ALL) {
            long cursor = 0;
            Marks mark = marks.get(source.kind());
            while (true) {
                var rows = jdbc.queryForList("SELECT "+source.columns()+" FROM "+source.table()+" WHERE id>? ORDER BY id LIMIT 500",cursor);
                if(rows.isEmpty()) break;
                for(var row : rows) {
                    observe(mark, source, row);
                    ingest(batch,source.kind(),row,mapping,erpSkuCodes,erpProductCodes,orderDays);
                    changed++;
                }
                cursor = number(rows.get(rows.size()-1),"id");
            }
        }
        validateRelations(batch);
        finishJob(batch,state,changed,0,"FULL",marks);
    }
    private void doIncremental(String batch, String parent, Map<String,Object> state) {
        // 重复业务键会使子记录归属的支付日发生跨分区变化（产生或解除两个方向），
        // 无法安全地用局部 cohort 复用表达，直接回退全量对账。
        if (hasDuplicateBusinessKeys(parent)) { doFull(batch, state); return; }
        Map<String,String> erpSkuCodes = new HashMap<>();
        Map<String,String> erpProductCodes = new HashMap<>();
        loadErpCodes(erpSkuCodes, erpProductCodes);
        // 商品明细缺少自身编码或映射时会从库存表补齐默认 SKU/商品编码；库存数量变化可增量重算库存，
        // 但有效编码映射变化会影响历史商品明细，无法靠库存分区复用表达，直接回退全量对账。
        if (erpCodesChanged(parent, erpSkuCodes, erpProductCodes)) { doFull(batch, state); return; }
        jdbc.update("UPDATE dc_job SET parent_batch_id=? WHERE id=?", parent, batch);
        Map<String,Marks> marks = loadMarks();
        Map<String,List<Map<String,Object>>> changed = new LinkedHashMap<>();
        for (var source : DataSources.ALL) {
            if (source.fullRefresh()) continue;
            var rows = changedRows(source, marks.get(source.kind()));
            if (!rows.isEmpty()) changed.put(source.kind(), rows);
        }
        Affected affected = new Affected();
        affected.inventory = true;
        for (var entry : changed.entrySet()) {
            String kind = entry.getKey();
            for (var row : entry.getValue()) {
                observe(marks.get(kind), DataSources.of(kind), row);
                long id = number(row, "id");
                if ("order".equals(kind)) {
                    // 商户、店铺、平台类型或订单号变化会改变订单业务键及其子记录归属，跨分区移动无法用局部 cohort 表达，回退全量。
                    if (orderBusinessKeyChanged(parent, id, row)) { affected.forceFull = true; break; }
                    String day = dayKey(row.get("pay_time"));
                    if (day == null) { affected.forceFull = true; break; }
                    affected.cohorts.add(day);
                    addOldPartition(affected, oldPartition(parent, kind, id), "order:");
                } else if ("refund".equals(kind) || "item".equals(kind)) {
                    String day = parentOrderDay(parent, row);
                    if (day == null) { affected.forceFull = true; break; }
                    affected.cohorts.add(day);
                    addOldPartition(affected, oldPartition(parent, kind, id), kind + ":");
                } else if ("purchase".equals(kind)) {
                    String day = dayKey(row.get("order_time"));
                    if (day == null) { affected.forceFull = true; break; }
                    affected.purchases.add(day);
                    addOldPartition(affected, oldPartition(parent, kind, id), "purchase:");
                }
            }
            if (affected.forceFull) break;
        }
        // 时间无法归入自然日的变更（未支付/缺失/异常时间）直接回退全量，避免漏算或遗留旧分区。
        if (affected.forceFull) { doFull(batch, state); return; }

        DataSources.Source orderSource = DataSources.of("order");
        DataSources.Source refundSource = DataSources.of("refund");
        DataSources.Source itemSource = DataSources.of("item");
        DataSources.Source purchaseSource = DataSources.of("purchase");
        DataSources.Source inventorySource = DataSources.of("inventory");
        Set<String> partitions = affected.partitionKeys();
        List<Object> copyArgs = new ArrayList<>();
        copyArgs.add(batch); copyArgs.add(parent); copyArgs.addAll(partitions);
        String placeholders = String.join(",", Collections.nCopies(partitions.size(), "?"));
        long reused = jdbc.update("INSERT INTO dc_fact(batch_id,kind,source_id,source_key,parent_key,shop_code,sku_code,product_code,warehouse_code,supplier_code,event_time,amount_minor,quantity,source_eligible,eligible,payload,partition_key) "
                        + "SELECT ?,kind,source_id,source_key,parent_key,shop_code,sku_code,product_code,warehouse_code,supplier_code,event_time,amount_minor,quantity,source_eligible,eligible,payload,partition_key "
                        + "FROM dc_fact WHERE batch_id=? AND partition_key NOT IN ("+placeholders+")", copyArgs.toArray());
        Map<String,String> mapping = loadMapping();
        Map<String,String> orderDays = new HashMap<>();
        long changedCount = 0;
        // 受影响支付日作为完整 cohort 重算：先取实际查询结果，再按 (kind, source_id) 从复制结果中剔除旧事实，
        // 避免只按分区或旧快照 parent_key 推断导致无效/跨境/孤立记录重关联时残留复制并触发主键冲突。
        for (String day : new TreeSet<>(affected.cohorts)) {
            var orders = selectOrdersForDay(orderSource, day);
            var refunds = selectChildrenForDay(refundSource, "r", day);
            var items = selectChildrenForDay(itemSource, "i", day);
            Set<FactRef> dayFacts = new LinkedHashSet<>();
            for (var row : orders) dayFacts.add(new FactRef("order", number(row, "id")));
            for (var row : refunds) dayFacts.add(new FactRef("refund", number(row, "id")));
            for (var row : items) dayFacts.add(new FactRef("item", number(row, "id")));
            affected.recomputedFacts.addAll(dayFacts);
            reused -= deleteRecomputedFacts(batch, dayFacts);
            for (var row : orders) {
                observe(marks.get("order"), orderSource, row);
                ingest(batch,"order",row,mapping,erpSkuCodes,erpProductCodes,orderDays); changedCount++;
            }
            for (var row : refunds) {
                observe(marks.get("refund"), refundSource, row);
                ingest(batch,"refund",row,mapping,erpSkuCodes,erpProductCodes,orderDays); changedCount++;
            }
            for (var row : items) {
                observe(marks.get("item"), itemSource, row);
                ingest(batch,"item",row,mapping,erpSkuCodes,erpProductCodes,orderDays); changedCount++;
            }
        }
        for (String day : new TreeSet<>(affected.purchases)) {
            for (var row : selectPurchasesForDay(purchaseSource, day)) {
                observe(marks.get("purchase"), purchaseSource, row);
                ingest(batch,"purchase",row,mapping,erpSkuCodes,erpProductCodes,orderDays); changedCount++;
            }
        }
        if (affected.inventory) {
            long cursor = 0;
            while (true) {
                var rows = jdbc.queryForList("SELECT "+inventorySource.columns()+" FROM "+inventorySource.table()+" WHERE id>? ORDER BY id LIMIT 500", cursor);
                if (rows.isEmpty()) break;
                for (var row : rows) {
                    observe(marks.get("inventory"), inventorySource, row);
                    ingest(batch,"inventory",row,mapping,erpSkuCodes,erpProductCodes,orderDays); changedCount++;
                }
                cursor = number(rows.get(rows.size()-1),"id");
            }
        }
        for (var issue : jdbc.queryForList("SELECT kind,source_id,rule_code,severity,message,partition_key FROM dc_issue WHERE batch_id=?", parent)) {
            String rule = text(issue, "rule_code");
            String partition = text(issue, "partition_key");
            if (RELATION_RULES.contains(rule) || partitions.contains(partition)
                    || affected.recomputedFacts.contains(new FactRef(text(issue, "kind"), number(issue, "source_id")))) continue;
            issue(batch, text(issue,"kind"), number(issue,"source_id"), rule, text(issue,"severity"), text(issue,"message"), partition);
        }
        validateRelations(batch);
        finishJob(batch,state,changedCount,reused,JSON.toJSONString(new ArrayList<>(partitions)),marks);
    }
    private record FactRef(String kind, long sourceId) {}
    private static final class Affected {
        final Set<String> cohorts = new LinkedHashSet<>();
        final Set<String> purchases = new LinkedHashSet<>();
        final Set<FactRef> recomputedFacts = new LinkedHashSet<>();
        boolean inventory;
        boolean forceFull;
        Set<String> partitionKeys() {
            Set<String> keys = new LinkedHashSet<>();
            for (String day : cohorts) {
                keys.add("order:"+day); keys.add("refund:"+day); keys.add("item:"+day);
            }
            for (String day : purchases) keys.add("purchase:"+day);
            if (inventory) keys.add("inventory:all");
            return keys;
        }
    }
    private static void addOldPartition(Affected affected, String partition, String prefix) {
        if (partition == null || !partition.startsWith(prefix)) return;
        String suffix = partition.substring(prefix.length());
        if ("undated".equals(suffix) || "unparented".equals(suffix)) { affected.forceFull = true; return; }
        if ("order:".equals(prefix)) affected.cohorts.add(suffix);
        else if ("refund:".equals(prefix) || "item:".equals(prefix)) affected.cohorts.add(suffix);
        else if ("purchase:".equals(prefix)) affected.purchases.add(suffix);
    }
    private void finishJob(String batch, Map<String,Object> state, long changed, long reused, String partitions, Map<String,Marks> marks) {
        long count = jdbc.queryForObject("SELECT COUNT(*) FROM dc_fact WHERE batch_id=?",Long.class,batch);
        long issues = jdbc.queryForObject("SELECT COUNT(*) FROM dc_issue WHERE batch_id=?",Long.class,batch);
        jdbc.update("UPDATE dc_job SET status='SUCCESS',finished_at=?,row_count=?,issue_count=?,mapping_version=?,changed_rows=?,reused_rows=?,changed_partitions=? WHERE id=?",
                now(),count,issues,number(state,"mapping_version"),changed,reused,partitions,batch);
        saveMarks(marks);
        jdbc.update("UPDATE dc_state SET batch_id=? WHERE id=1",batch);
    }
    private Map<String,String> loadMapping() {
        Map<String,String> mapping = new HashMap<>();
        jdbc.queryForList("SELECT * FROM dc_mapping").forEach(m -> mapping.put(m.get("entity_type")+":"+m.get("source_key"),text(m,"canonical_code")));
        return mapping;
    }
    private List<Map<String,Object>> changedRows(DataSources.Source source, Marks mark) {
        long threshold = Math.max(0L, mark.maxUpdated - Math.max(0L, overlapSeconds) * 1000L);
        Timestamp since = new Timestamp(threshold);
        List<Map<String,Object>> out = new ArrayList<>();
        long cursor = 0;
        while (true) {
            var rows = jdbc.queryForList("SELECT "+source.columns()+" FROM "+source.table()
                    +" WHERE (id>? OR "+source.incrementalColumn()+" > ?) AND id>? ORDER BY id LIMIT 500",
                    mark.maxId, since, cursor);
            if (rows.isEmpty()) break;
            out.addAll(rows);
            cursor = number(rows.get(rows.size()-1),"id");
        }
        return out;
    }
    private static final class Marks {
        long maxId;
        long maxUpdated;
    }
    private Map<String,Marks> loadMarks() {
        Map<String,Marks> marks = new LinkedHashMap<>();
        for (var source : DataSources.ALL) marks.put(source.kind(), new Marks());
        for (var row : jdbc.queryForList("SELECT * FROM dc_watermark")) {
            Marks mark = marks.get(text(row,"source_kind"));
            if (mark != null) { mark.maxId = number(row,"last_source_id"); mark.maxUpdated = number(row,"last_updated_at"); }
        }
        return marks;
    }
    private void saveMarks(Map<String,Marks> marks) {
        for (var entry : marks.entrySet()) {
            Marks mark = entry.getValue();
            int updated = jdbc.update("UPDATE dc_watermark SET last_source_id=?,last_updated_at=?,updated_at=? WHERE source_kind=?",
                    mark.maxId, mark.maxUpdated, now(), entry.getKey());
            if (updated == 0) jdbc.update("INSERT INTO dc_watermark(source_kind,last_source_id,last_updated_at,updated_at) VALUES(?,?,?,?)",
                    entry.getKey(), mark.maxId, mark.maxUpdated, now());
        }
    }
    private static void observe(Marks mark, DataSources.Source source, Map<String,Object> row) {
        if (mark == null) return;
        mark.maxId = Math.max(mark.maxId, number(row, "id"));
        mark.maxUpdated = Math.max(mark.maxUpdated, updateMillis(row.get(source.incrementalColumn())));
    }
    static long updateMillis(Object value) {
        if (value == null) return 0;
        if (value instanceof Timestamp ts) return ts.getTime();
        if (value instanceof LocalDateTime ldt) return ldt.atZone(ZONE).toInstant().toEpochMilli();
        if (value instanceof OffsetDateTime odt) return odt.toInstant().toEpochMilli();
        if (value instanceof java.util.Date date) return date.getTime();
        if (value instanceof Number number) {
            long n = number.longValue();
            return Math.abs(n) >= 1_000_000_000_000L ? n : n * 1000L;
        }
        String text = value.toString().trim();
        if (text.isEmpty()) return 0;
        try {
            long n = new BigDecimal(text).longValueExact();
            return n >= 1_000_000_000_000L ? n : n * 1000L;
        } catch (RuntimeException ignored) { }
        try { return Instant.parse(text).toEpochMilli(); } catch (RuntimeException ignored) { }
        try { return OffsetDateTime.parse(text).toInstant().toEpochMilli(); } catch (RuntimeException ignored) { }
        try { return LocalDateTime.parse(text.replace(' ', 'T')).atZone(ZONE).toInstant().toEpochMilli(); } catch (RuntimeException ignored) { }
        return 0;
    }
    private boolean hasDuplicateBusinessKeys(String parentBatch) {
        Long old = jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT 1 FROM dc_fact WHERE batch_id=? AND kind IN ('order','refund','purchase') GROUP BY kind,"+exactKeyGroup("source_key")+" HAVING COUNT(*)>1) duplicated", Long.class, parentBatch);
        if (old != null && old > 0) return true;
        return sourceHasDuplicate("oms_shop_order", "merchant_id,shop_id,shop_type,order_id")
                || sourceHasDuplicate("oms_shop_refund", "merchant_id,shop_id,shop_type,after_id")
                || sourceHasDuplicate("erp_purchase_order", "merchant_id,shop_id,order_num");
    }
    private boolean sourceHasDuplicate(String table, String businessColumns) {
        String groupBy = Arrays.stream(businessColumns.split(",")).map(String::trim).map(this::exactKeyGroup)
                .reduce((a, b) -> a + "," + b).orElseThrow();
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT 1 FROM "+table+" GROUP BY "+groupBy+" HAVING COUNT(*)>1) duplicated", Long.class);
        return count != null && count > 0;
    }
    /** 批量清理复制结果中被实际重算覆盖的旧事实，避免逐条 DELETE 带来的往返开销。 */
    private long deleteRecomputedFacts(String batch, Set<FactRef> facts) {
        Map<String,List<Long>> byKind = new LinkedHashMap<>();
        for (FactRef fact : facts) byKind.computeIfAbsent(fact.kind(), key -> new ArrayList<>()).add(fact.sourceId());
        long deleted = 0;
        for (var entry : byKind.entrySet()) {
            List<Long> ids = entry.getValue();
            for (int offset = 0; offset < ids.size(); offset += 500) {
                List<Long> chunk = ids.subList(offset, Math.min(offset + 500, ids.size()));
                String mark = String.join(",", Collections.nCopies(chunk.size(), "?"));
                List<Object> args = new ArrayList<>();
                args.add(batch); args.add(entry.getKey()); args.addAll(chunk);
                deleted += jdbc.update("DELETE FROM dc_fact WHERE batch_id=? AND kind=? AND source_id IN ("+mark+")", args.toArray());
            }
        }
        return deleted;
    }
    private String oldPartition(String batch, String kind, long sourceId) {
        var rows = jdbc.queryForList("SELECT partition_key FROM dc_fact WHERE batch_id=? AND kind=? AND source_id=?", batch, kind, sourceId);
        return rows.isEmpty() ? null : text(rows.get(0), "partition_key");
    }
    /** 与父快照中的订单原始行比较业务键四字段，保持与全量对账一致的原始键语义（不做 trim）。 */
    private boolean orderBusinessKeyChanged(String parentBatch, long sourceId, Map<String,Object> row) {
        var rows = jdbc.queryForList("SELECT payload FROM dc_fact WHERE batch_id=? AND kind='order' AND source_id=?", parentBatch, sourceId);
        if (rows.isEmpty()) return false;
        Map<String,Object> old = JSON.parseObject(text(rows.get(0), "payload"));
        if (old == null) return false;
        for (String field : List.of("merchant_id", "shop_id", "shop_type", "order_id")) {
            if (!text(old, field).equals(text(row, field))) return true;
        }
        return false;
    }
    private String parentOrderDay(String parentBatch, Map<String,Object> row) {
        String orderId = text(row, "order_id");
        if (orderId.isBlank()) return null;
        List<Object> orderArgs = new ArrayList<>();
        orderArgs.add(row.get("merchant_id")); orderArgs.add(row.get("shop_id")); orderArgs.add(row.get("shop_type"));
        String orderKey = exactKeyParam("order_id", orderId, orderArgs);
        var rows = jdbc.queryForList("SELECT pay_time FROM oms_shop_order WHERE merchant_id=? AND shop_id=? AND shop_type=? AND "+orderKey+" LIMIT 1", orderArgs.toArray());
        if (!rows.isEmpty()) return dayKey(rows.get(0).get("pay_time"));
        // 来源订单已被硬删除时，仍可从父快照定位原支付日触发该日 cohort 重算/隔离。
        String platform = text(row,"merchant_id")+":"+text(row,"shop_id")+":"+text(row,"shop_type");
        List<Object> oldArgs = new ArrayList<>();
        oldArgs.add(parentBatch);
        String oldKey = exactKeyParam("source_key", platform+":"+orderId, oldArgs);
        var old = jdbc.queryForList("SELECT partition_key FROM dc_fact WHERE batch_id=? AND kind='order' AND "+oldKey, oldArgs.toArray());
        if (old.isEmpty()) return null;
        String partition = text(old.get(0),"partition_key");
        if (!partition.startsWith("order:")) return null;
        String day = partition.substring("order:".length());
        return "undated".equals(day) ? null : day;
    }
    private List<Map<String,Object>> selectOrdersForDay(DataSources.Source source, String day) {
        LocalDate date = LocalDate.parse(day);
        long start = date.atStartOfDay(ZONE).toEpochSecond(), end = date.plusDays(1).atStartOfDay(ZONE).toEpochSecond();
        return jdbc.queryForList("SELECT "+source.columns()+" FROM "+source.table()
                +" WHERE (pay_time>=? AND pay_time<?) OR (pay_time>=? AND pay_time<?) ORDER BY id", start, end, start*1000L, end*1000L);
    }
    private List<Map<String,Object>> selectChildrenForDay(DataSources.Source source, String alias, String day) {
        LocalDate date = LocalDate.parse(day);
        long start = date.atStartOfDay(ZONE).toEpochSecond(), end = date.plusDays(1).atStartOfDay(ZONE).toEpochSecond();
        String columns = Arrays.stream(source.columns().split(",")).map(String::trim)
                .map(c -> alias+"."+c+" AS "+c).reduce((a,b) -> a+","+b).orElse("*");
        String exists = " FROM "+source.table()+" "+alias+" WHERE EXISTS (SELECT 1 FROM oms_shop_order o"
                + " WHERE o.merchant_id="+alias+".merchant_id AND o.shop_id="+alias+".shop_id"
                + " AND o.shop_type="+alias+".shop_type AND "+exactKeyEquals("o.order_id",alias+".order_id")
                + " AND ((o.pay_time>=? AND o.pay_time<?) OR (o.pay_time>=? AND o.pay_time<?)))"
                + " ORDER BY "+alias+".id";
        return jdbc.queryForList("SELECT "+columns+exists, start, end, start*1000L, end*1000L);
    }
    private List<Map<String,Object>> selectPurchasesForDay(DataSources.Source source, String day) {
        LocalDate date = LocalDate.parse(day);
        long start = date.atStartOfDay(ZONE).toEpochSecond(), end = date.plusDays(1).atStartOfDay(ZONE).toEpochSecond();
        return jdbc.queryForList("SELECT "+source.columns()+" FROM "+source.table()
                +" WHERE (order_time>=? AND order_time<?) OR (order_time>=? AND order_time<?) ORDER BY id", start, end, start*1000L, end*1000L);
    }
    private void loadErpCodes(Map<String,String> skuCodes, Map<String,String> productCodes) {
        for (var row : jdbc.queryForList("SELECT merchant_id,sku_id,sku_code,goods_id,goods_num,is_delete FROM o_goods_inventory")) {
            if (number(row, "is_delete") != 0) continue;
            String merchant = text(row, "merchant_id");
            putCode(skuCodes, erpKey(merchant, text(row, "sku_id")), text(row, "sku_code"));
            putCode(productCodes, erpKey(merchant, text(row, "goods_id")), text(row, "goods_num"));
        }
    }
    /** 从父快照库存事实的原始 payload 还原当时的有效 ERP 编码映射，再与本次源表重建结果比较。 */
    private boolean erpCodesChanged(String parentBatch, Map<String,String> skuCodes, Map<String,String> productCodes) {
        Map<String,String> oldSku = new HashMap<>();
        Map<String,String> oldProduct = new HashMap<>();
        for (var row : jdbc.queryForList("SELECT payload FROM dc_fact WHERE batch_id=? AND kind='inventory' ORDER BY source_id", parentBatch)) {
            Map<String,Object> payload = JSON.parseObject(text(row, "payload"));
            if (payload == null || number(payload, "is_delete") != 0) continue;
            String merchant = text(payload, "merchant_id");
            putCode(oldSku, erpKey(merchant, text(payload, "sku_id")), text(payload, "sku_code"));
            putCode(oldProduct, erpKey(merchant, text(payload, "goods_id")), text(payload, "goods_num"));
        }
        return !oldSku.equals(skuCodes) || !oldProduct.equals(productCodes);
    }
    private void ingest(String batch,String kind,Map<String,Object> r,Map<String,String> mapping,Map<String,String> erpSkuCodes,Map<String,String> erpProductCodes,Map<String,String> orderDays) {
        long id=number(r,"id");
        String scope=text(r,"merchant_id")+":"+text(r,"shop_id");
        String platform=scope+":"+text(r,"shop_type");
        String key=kind+":"+id, parent=null, sku=null, product=null, warehouse=null, supplier=null;
        String shop=resolve(mapping,"shop",scope);
        String partitionKey=initialPartition(kind,r,platform,orderDays);
        Long event=null; long amount=0, quantity=0; int eligible=1;
        try {
            if(r.get("merchant_id")==null || r.get("shop_id")==null)
                throw new IllegalArgumentException("商户或店铺身份缺失");
            if(Set.of("order","refund","item").contains(kind) && r.get("shop_type")==null)
                throw new IllegalArgumentException("平台类型缺失");
            if(Set.of("order","refund","item").contains(kind) && Set.of(800L,850L).contains(number(r,"shop_type")))
                throw new IllegalArgumentException("跨境来源尚无币种与汇率转换，暂不计入人民币指标");
            switch(kind) {
                case "order" -> {
                    key=platform+":"+text(r,"order_id");
                    if(text(r,"order_id").isBlank()) throw new IllegalArgumentException("平台订单号缺失");
                    if(r.get("payment_amount")==null) throw new IllegalArgumentException("支付金额缺失");
                    if(r.get("order_status")==null) throw new IllegalArgumentException("订单状态缺失");
                    String day=dayKey(r.get("pay_time"));
                    if(!text(r,"order_id").isBlank() && !text(r,"merchant_id").isBlank() && !text(r,"shop_id").isBlank())
                        orderDays.put(platform+":"+text(r,"order_id"), day==null?"undated":day);
                    amount=number(r,"payment_amount");
                    // 待付款一律排除。取消、关闭、新订单、锁定、删除只有在没有支付时间时才排除，已支付的仍留给退款冲减。
                    if(unpaidOrder(r)) eligible=0;
                    else event=epoch(r.get("pay_time"));
                }
                case "refund" -> {
                    key=platform+":"+text(r,"after_id"); parent=platform+":"+text(r,"order_id");
                    if(text(r,"after_id").isBlank() || text(r,"order_id").isBlank()) throw new IllegalArgumentException("退款单号或原订单号缺失");
                    eligible=number(r,"refund_status")==3 ? 1 : 0;
                    if(r.get("refund_amount")==null) throw new IllegalArgumentException("退款金额缺失");
                    amount=number(r,"refund_amount");
                }
                case "item" -> {
                    quantity=number(r,"quantity");
                    // 与订单业务键保持一致的原始字段语义：仅判空，不 trim 后改变关联键。
                    String platformOrderId=text(r,"order_id");
                    if(platformOrderId.isBlank())
                        issue(batch,kind,id,"MISSING_ORDER_NO","WARN","平台订单号缺失，无法关联订单",partitionKey);
                    else parent=platform+":"+platformOrderId;
                    String merchant=text(r,"merchant_id");
                    String platformSku=blankToNull(text(r,"sku_id"))==null?null:platform+":"+text(r,"sku_id");
                    String erpSkuKey=erpKey(merchant,text(r,"erp_goods_sku_id"));
                    sku=mappedCode(mapping,"sku",platformSku,erpSkuKey);
                    if(sku==null) sku=blankToNull(text(r,"sku_code"));
                    if(sku==null && erpSkuKey!=null) sku=blankToNull(erpSkuCodes.get(erpSkuKey));
                    if(sku==null) sku=blankToNull(text(r,"outer_sku_id"));
                    if(sku==null) {
                        if(platformSku==null) throw new IllegalArgumentException("平台 SKU 缺失");
                        sku=platformSku;
                        issue(batch,kind,id,"UNMAPPED_SKU","WARN","SKU 没有手工映射、规格编码或 ERP SKU，暂保留来源编码；补齐后重新同步",partitionKey);
                    }
                    String platformProduct=blankToNull(text(r,"product_id"))==null?null:platform+":"+text(r,"product_id");
                    String erpProductKey=erpKey(merchant,text(r,"erp_goods_id"));
                    product=mappedCode(mapping,"product",platformProduct,erpProductKey);
                    if(product==null && erpProductKey!=null) product=blankToNull(erpProductCodes.get(erpProductKey));
                    if(product==null) product=blankToNull(text(r,"outer_product_id"));
                    if(product==null) product=platformProduct;
                }
                case "inventory" -> {
                    if(r.get("sku_id")==null || r.get("warehouse_id")==null || r.get("available_quantity")==null || r.get("quantity")==null || r.get("locked_quantity")==null)
                        throw new IllegalArgumentException("库存 SKU、仓库或数量字段缺失");
                    String merchant=text(r,"merchant_id");
                    String erpSkuKey="erp:"+merchant+":"+text(r,"sku_id");
                    sku=mappedCode(mapping,"sku",erpSkuKey);
                    if(sku==null) sku=blankToNull(text(r,"sku_code"));
                    if(sku==null) sku=blankToNull(erpSkuCodes.get(erpSkuKey));
                    if(sku==null) sku=erpSkuKey;
                    String erpProductKey=erpKey(merchant,text(r,"goods_id"));
                    product=mappedCode(mapping,"product",erpProductKey);
                    if(product==null) product=blankToNull(text(r,"goods_num"));
                    if(product==null && erpProductKey!=null) product=blankToNull(erpProductCodes.get(erpProductKey));
                    if(product==null) product=erpProductKey;
                    warehouse=resolve(mapping,"warehouse",merchant+":"+text(r,"warehouse_id"));
                    quantity=number(r,"available_quantity");
                    eligible=number(r,"is_delete")==0 ? 1 : 0;
                    if(number(r,"quantity")-number(r,"locked_quantity")!=quantity)
                        issue(batch,kind,id,"STOCK_BALANCE","WARN","可用库存不等于总库存减锁定库存",partitionKey);
                }
                case "purchase" -> {
                    key=scope+":"+text(r,"order_num"); event=epoch(r.get("order_time"));
                    if(r.get("order_amount")==null) throw new IllegalArgumentException("采购金额缺失");
                    amount=new BigDecimal(text(r,"order_amount")).movePointRight(2).longValueExact();
                    supplier=resolve(mapping,"supplier",text(r,"merchant_id")+":"+text(r,"supplier_id"));
                    warehouse=resolve(mapping,"warehouse",text(r,"merchant_id")+":"+text(r,"warehouse_id"));
                    eligible=number(r,"status")==99 ? 0 : 1;
                }
                default -> throw new IllegalArgumentException("未知来源");
            }
            if(amount<0 || quantity<0) throw new IllegalArgumentException("金额或数量为负数");
        } catch (IllegalArgumentException | ArithmeticException ex) {
            eligible=0;
            issue(batch,kind,id,"INVALID_VALUE","ERROR",ex.getMessage()==null ? "字段格式无效" : ex.getMessage(),partitionKey);
        }
        jdbc.update("INSERT INTO dc_fact(batch_id,kind,source_id,source_key,parent_key,shop_code,sku_code,product_code,warehouse_code,supplier_code,event_time,amount_minor,quantity,source_eligible,eligible,payload,partition_key) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                batch,kind,id,key,parent,shop,sku,product,warehouse,supplier,event,amount,quantity,eligible,eligible,JSON.toJSONString(r),partitionKey);
    }
    private static String initialPartition(String kind, Map<String,Object> r, String platform, Map<String,String> orderDays) {
        return switch (kind) {
            case "order" -> { String day = dayKey(r.get("pay_time")); yield "order:" + (day == null ? "undated" : day); }
            case "refund", "item" -> {
                String day = orderDays.get(platform + ":" + text(r, "order_id"));
                yield kind + ":" + (day == null ? "unparented" : day);
            }
            case "inventory" -> "inventory:all";
            case "purchase" -> { String day = dayKey(r.get("order_time")); yield "purchase:" + (day == null ? "undated" : day); }
            default -> kind + ":unknown";
        };
    }
    private static String dayKey(Object value) {
        if (value == null) return null;
        try { return Instant.ofEpochSecond(epoch(value)).atZone(ZONE).toLocalDate().toString(); }
        catch (RuntimeException ex) { return null; }
    }
    static Long epoch(Object value) {
        if(value==null) throw new IllegalArgumentException("业务时间缺失");
        long v=new BigDecimal(value.toString()).longValueExact();
        if(v>=1_000_000_000_000L) v/=1000; // Accept platform seconds and milliseconds explicitly.
        if(v<946684800L || v>4102444800L) throw new IllegalArgumentException("业务时间超出2000至2100年范围");
        return v;
    }
    private static String resolve(Map<String,String> mapping,String type,String key) {
        return mapping.getOrDefault(type+":"+key,key);
    }
    private void validateRelations(String batch) {
        // 源数据自身有效性保留在 source_eligible；每次发布前先回到源级状态，再重新应用跨记录关系规则。
        // 这样复用自分区的旧 eligible=0 不会永久固化，已解除的重复键/孤立状态可以恢复。
        jdbc.update("UPDATE dc_fact SET eligible=source_eligible WHERE batch_id=?", batch);
        for(String kind:List.of("order","refund","purchase")) {
            var duplicates=jdbc.queryForList("SELECT MIN(source_key) AS duplicate_key FROM dc_fact WHERE batch_id=? AND kind=? GROUP BY "+exactKeyGroup("source_key")+" HAVING COUNT(*)>1",batch,kind);
            for(var duplicate:duplicates) {
                String duplicateKey=text(duplicate,"duplicate_key");
                List<Object> keyArgs=new ArrayList<>(List.of(batch,kind));
                String exactKey=exactKeyParam("source_key",duplicateKey,keyArgs);
                for(var row:jdbc.queryForList("SELECT source_id,partition_key FROM dc_fact WHERE batch_id=? AND kind=? AND "+exactKey,keyArgs.toArray()))
                    issue(batch,kind,number(row,"source_id"),"DUPLICATE_KEY","ERROR","业务键重复，本组全部隔离；修正源数据后重试",text(row,"partition_key"));
                jdbc.update("UPDATE dc_fact SET eligible=0 WHERE batch_id=? AND kind=? AND "+exactKey,keyArgs.toArray());
            }
        }
        var orphans=jdbc.queryForList("SELECT r.source_id,r.partition_key FROM dc_fact r WHERE r.batch_id=? AND r.kind='refund' AND r.eligible=1 AND NOT EXISTS (SELECT 1 FROM dc_fact o WHERE o.batch_id=r.batch_id AND o.kind='order' AND o.eligible=1 AND "+exactKeyEquals("o.source_key","r.parent_key")+")",batch);
        for(var row:orphans) {
            long id=number(row,"source_id");
            issue(batch,"refund",id,"ORPHAN_REFUND","ERROR","成功退款未匹配有效支付订单，不计入净销售额",text(row,"partition_key"));
            jdbc.update("UPDATE dc_fact SET eligible=0 WHERE batch_id=? AND kind='refund' AND source_id=?",batch,id);
        }
        var over=jdbc.queryForList("SELECT o.source_id,o.partition_key FROM dc_fact o JOIN dc_fact r ON r.batch_id=o.batch_id AND "+exactKeyEquals("r.parent_key","o.source_key")+" AND r.kind='refund' AND r.eligible=1 WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1 GROUP BY o.source_id,o.amount_minor,o.partition_key HAVING SUM(r.amount_minor)>o.amount_minor",batch);
        for(var row:over) issue(batch,"order",number(row,"source_id"),"REFUND_EXCEEDS_PAYMENT","WARN","成功退款超过实付，保留实际金额并提示核查；不会强行归零",text(row,"partition_key"));
        var looseItems=jdbc.queryForList("SELECT i.source_id,i.partition_key FROM dc_fact i WHERE i.batch_id=? AND i.kind='item' AND i.parent_key IS NOT NULL AND i.parent_key<>'' AND NOT EXISTS (SELECT 1 FROM dc_fact o WHERE o.batch_id=i.batch_id AND o.kind='order' AND "+exactKeyEquals("o.source_key","i.parent_key")+")",batch);
        for(var row:looseItems) issue(batch,"item",number(row,"source_id"),"ORPHAN_ITEM","WARN","商品明细的平台订单号在本快照中没有对应订单",text(row,"partition_key"));
    }
    private void issue(String batch,String kind,long id,String rule,String severity,String message,String partitionKey) {
        jdbc.update("INSERT INTO dc_issue(id,batch_id,kind,source_id,rule_code,severity,message,partition_key) VALUES(?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(),batch,kind,id,rule,severity,message.substring(0,Math.min(400,message.length())),partitionKey==null?"":partitionKey);
    }
    public String publishedBatch(String requested) {
        String batch=requested;
        if(batch==null || batch.isBlank()) batch=jdbc.queryForObject("SELECT batch_id FROM dc_state WHERE id=1",String.class);
        if(batch==null) throw new IllegalArgumentException("尚无成功快照，请先在数据接入中同步");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM dc_job WHERE id=? AND status='SUCCESS'",Long.class,batch)!=1)
            throw new IllegalArgumentException("快照不存在或未发布");
        return batch;
    }
    public Map<String,Object> metrics(LocalDate from,LocalDate to,String shop,String requested) {
        validateRange(from,to);
        String batch=publishedBatch(requested);
        var snapshot=jdbc.queryForMap("SELECT started_at,finished_at,mapping_version,issue_count,metric_version FROM dc_job WHERE id=?",batch);
        if(!VERSION.equals(snapshot.get("metric_version"))) throw new IllegalArgumentException("该历史快照指标版本未被当前服务支持，请使用对应版本服务复核");
        long start=from.atStartOfDay(ZONE).toEpochSecond(),end=to.plusDays(1).atStartOfDay(ZONE).toEpochSecond();
        String filter=" AND o.event_time>=? AND o.event_time<?";
        List<Object> args=new ArrayList<>(List.of(batch,start,end));
        if(shop!=null && !shop.isBlank()) {filter+=" AND o.shop_code=?"; args.add(shop);}
        var paid=jdbc.queryForMap("SELECT COUNT(*) AS orders,COALESCE(SUM(o.amount_minor),0) AS paid FROM dc_fact o WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1"+filter,args.toArray());
        BigDecimal refund=jdbc.queryForObject("SELECT COALESCE(SUM(r.amount_minor),0) FROM dc_fact o JOIN dc_fact r ON r.batch_id=o.batch_id AND r.kind='refund' AND r.eligible=1 AND "+exactKeyEquals("r.parent_key","o.source_key")+" WHERE o.batch_id=? AND o.kind='order' AND o.eligible=1"+filter,BigDecimal.class,args.toArray());
        BigDecimal payment=decimal(paid.get("paid"));
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("batchId",batch); result.put("metricVersion",VERSION); result.put("timezone",ZONE.toString());
        result.put("from",from.toString()); result.put("to",to.toString()); result.put("shop",shop==null?"":shop);
        result.put("currency","CNY"); result.put("paidOrders",paid.get("orders"));
        result.put("paidAmount",payment.movePointLeft(2)); result.put("refundAmount",refund.movePointLeft(2));
        result.put("netSales",payment.subtract(refund).movePointLeft(2));
        List<Object> stockArgs=new ArrayList<>(List.of(batch));
        String shopFilter="";
        if(shop!=null && !shop.isBlank()) {shopFilter=" AND shop_code=?";stockArgs.add(shop);}
        result.put("availableStock",jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM dc_fact WHERE batch_id=? AND kind='inventory' AND eligible=1"+shopFilter,BigDecimal.class,stockArgs.toArray()));
        result.put("purchaseAmount",jdbc.queryForObject("SELECT COALESCE(SUM(o.amount_minor),0) FROM dc_fact o WHERE o.batch_id=? AND o.kind='purchase' AND o.eligible=1"+filter,BigDecimal.class,args.toArray()).movePointLeft(2));
        result.put("snapshot",snapshot);
        result.put("excludedRows",jdbc.queryForObject("SELECT COUNT(DISTINCT CONCAT(kind,':',source_id)) FROM dc_issue WHERE batch_id=? AND severity='ERROR'",Long.class,batch));
        result.put("definitions",definitions());
        return result;
    }
    public static void validateRange(LocalDate from,LocalDate to) {
        if(from==null || to==null || to.isBefore(from) || java.time.temporal.ChronoUnit.DAYS.between(from,to)>366)
            throw new IllegalArgumentException("请选择不超过367个自然日的有效日期范围");
    }
    public static List<Map<String,String>> definitions() {
        return List.of(
            Map.of("code","paidAmount","name","支付金额","unit","元/CNY","definition","按 Asia/Shanghai 支付日期筛选平台订单实付。状态21不计入。状态0、11、13、22、29且支付时间为空或0视为未支付，不计入也不记质量错误。这些状态已有支付时间则保留，由成功退款冲减。待发货、已发货、已完成等状态缺少支付时间按质量错误隔离。不混入内部订单。源金额须为人民币分。"),
            Map.of("code","refundAmount","name","该批订单成功退款","unit","元/CNY","definition","归属于筛选支付期订单、截至快照的 refund_status=3 退款。不是退款发生期现金流；不以售后成功替代退款成功。"),
            Map.of("code","netSales","name","净销售额（支付批次）","unit","元/CNY","definition","支付金额减该批订单截至快照的成功退款；保留源支付字段含运费/税费口径，不等同财务确认收入。"),
            Map.of("code","availableStock","name","快照可用库存","unit","件","definition","同步时 ERP 自有库存 available_quantity 合计；排除删除或隔离行；不随支付日期变化。"),
            Map.of("code","purchaseAmount","name","采购订单金额","unit","元/CNY","definition","按采购 order_time 日期统计 order_amount；排除状态99；不代表采购付款或成本。"));
    }
    public static List<Map<String,String>> derivedDefinitions() {
        return List.of(
            Map.of("code","paidOrders","name","支付订单数","unit","单","definition","筛选支付期内 eligible=1 的平台订单笔数；重复业务键整组隔离不计入。"),
            Map.of("code","refundRate","name","退款率","unit","小数","definition","成功退款 ÷ 支付金额，保留 4 位小数；支付金额为 0 时为空，不按 0 处理。"),
            Map.of("code","avgOrderValue","name","客单价","unit","元/单","definition","支付金额 ÷ 支付订单数，保留 2 位小数；仅表示支付批次口径的笔单价，不是利润或成本指标。"));
    }
    public static List<Map<String,String>> dimensions() {
        return List.of(
            Map.of("code","shop","name","统一店铺","definition","按 dc_mapping 映射后的统一店铺编码拆解；映射变更只影响新快照。"),
            Map.of("code","time:day","name","自然日","definition","Asia/Shanghai 自然日，趋势桶为 YYYY-MM-DD。"),
            Map.of("code","time:week","name","自然周","definition","周一为桶起点，桶标识为 YYYY-MM-DD，from/to 给出实际覆盖日期。"),
            Map.of("code","time:month","name","自然月","definition","自然月，桶标识为 YYYY-MM，from/to 给出实际覆盖日期。"));
    }
    public Map<String,Object> rows(String kind,String batch,int page,int size,boolean issues) {
        if(page<1 || page>100000 || size<1 || size>100) throw new IllegalArgumentException("分页参数无效");
        DataSources.of(kind); batch=publishedBatch(batch);
        String table=issues?"dc_issue":"dc_fact";
        return Map.of("batchId",batch,"total",jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE batch_id=? AND kind=?",Long.class,batch,kind),
                "rows",jdbc.queryForList("SELECT * FROM "+table+" WHERE batch_id=? AND kind=? ORDER BY source_id LIMIT ? OFFSET ?",batch,kind,size,(page-1)*size));
    }
    public Map<String,Object> lineage(String kind,long id,String requested) {
        var source=DataSources.of(kind); String batch=publishedBatch(requested);
        var rows=jdbc.queryForList("SELECT * FROM dc_fact WHERE batch_id=? AND kind=? AND source_id=?",batch,kind,id);
        if(rows.isEmpty()) throw new IllegalArgumentException("快照中无此记录");
        var fact=rows.get(0);
        String parentKey=text(fact,"parent_key");
        String sourceKey=text(fact,"source_key");
        List<Map<String,Object>> parent;
        if (parentKey.isBlank()) parent=List.of();
        else {
            List<Object> args=new ArrayList<>(List.of(batch));
            String condition=exactKeyParam("source_key",parentKey,args);
            parent=jdbc.queryForList("SELECT * FROM dc_fact WHERE batch_id=? AND kind='order' AND "+condition,args.toArray());
        }
        List<Map<String,Object>> related;
        if (sourceKey.isBlank()) related=List.of();
        else {
            List<Object> args=new ArrayList<>(List.of(batch));
            String condition=exactKeyParam("parent_key",sourceKey,args);
            related=jdbc.queryForList("SELECT * FROM dc_fact WHERE batch_id=? AND "+condition+" AND kind IN ('refund','item') ORDER BY kind,source_id LIMIT 200",args.toArray());
        }
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("sourceTable",source.table()); result.put("sourceId",id); result.put("batchId",batch);
        result.put("metricVersion",VERSION); result.put("fact",fact);
        result.put("issues",jdbc.queryForList("SELECT * FROM dc_issue WHERE batch_id=? AND kind=? AND source_id=?",batch,kind,id));
        result.put("parent",parent); result.put("related",related);
        return result;
    }
    private static boolean unpaidOrder(Map<String,Object> row) {
        long status=number(row,"order_status");
        return status==21 || (UNPAID_STATUSES.contains(status) && missingTime(row.get("pay_time")));
    }
    private static boolean missingTime(Object value) {
        if(value==null) return true;
        try {return new BigDecimal(value.toString()).longValueExact()==0;}
        catch(RuntimeException ex) {return false;}
    }
    private static String erpKey(String merchantId,String entityId) {
        if(entityId==null || entityId.isBlank() || "0".equals(entityId)) return null;
        return "erp:"+merchantId+":"+entityId;
    }
    private static String mappedCode(Map<String,String> mapping,String type,String... keys) {
        if(keys==null) return null;
        for(String key:keys) {
            if(key==null || key.isBlank()) continue;
            String code=blankToNull(mapping.get(type+":"+key));
            if(code!=null) return code;
        }
        return null;
    }
    private static void putCode(Map<String,String> codes,String key,String code) {
        String normalized=blankToNull(code);
        if(key==null || normalized==null) return;
        String previous=codes.get(key);
        if(previous==null) codes.put(key,normalized);
        else if(!previous.equals(normalized)) codes.put(key,"");
    }
    private static String blankToNull(String value) {
        if(value==null) return null;
        String trimmed=value.trim();
        return trimmed.isEmpty()?null:trimmed;
    }
    static long number(Map<String,Object> row,String key) {
        Object value=row.get(key);
        if(value==null) return 0;
        // MySQL Connector/J 默认把 TINYINT(1)（如 is_delete、status）映射为 Boolean，先归一化为 0/1
        if(value instanceof Boolean b) return b?1:0;
        if(value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte)
            return ((Number)value).longValue();
        return new BigDecimal(value.toString().trim()).longValueExact();
    }
    static String text(Map<String,Object> row,String key) {return row.get(key)==null?"":row.get(key).toString();}
    static BigDecimal decimal(Object n) {
        if(n==null) return BigDecimal.ZERO;
        if(n instanceof Boolean b) return b?BigDecimal.ONE:BigDecimal.ZERO;
        return new BigDecimal(n.toString().trim());
    }
    private static long now() {return System.currentTimeMillis();}
}