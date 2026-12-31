package com.aierp.erp.testutil;

import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 测试用真实 DDL 加载器：从仓库 docs/qihang-erp.sql 提取指定表的真实 CREATE TABLE 定义，
 * 并转换为 H2（MySQL 模式）可执行的建表语句。
 *
 * 目的：避免手写测试建表语句与真实 DDL 漂移（例如漏掉 NOT NULL 约束导致错误 1364/23502 测不出来）。
 */
public final class TestSchemaLoader {

    private TestSchemaLoader() {
    }

    public static Path resolveDocsDir() {
        Path[] candidates = {
                Paths.get("..", "docs"),
                Paths.get("docs"),
                Paths.get("qihang-erp-open", "docs"),
                Paths.get("..", "qihang-erp-open", "docs")
        };
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.exists(normalized.resolve("qihang-erp.sql"))) {
                return normalized;
            }
        }
        throw new IllegalStateException("Cannot locate docs/qihang-erp.sql from working dir " + Paths.get("").toAbsolutePath());
    }

    public static String readSqlFile(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read SQL file: " + file, e);
        }
    }

    /** 按行提取指定表的 CREATE TABLE 原文块（遇到独立行首 ')' 结束）。 */
    public static Map<String, String> extractCreateTables(String sql, Set<String> wantedTables) {
        Map<String, String> result = new LinkedHashMap<>();
        Map<String, StringBuilder> builders = new LinkedHashMap<>();
        String current = null;
        for (String rawLine : sql.split("\\R")) {
            String line = rawLine.strip();
            if (current == null) {
                for (String table : wantedTables) {
                    if (line.startsWith("CREATE TABLE `" + table + "`") || line.startsWith("CREATE TABLE IF NOT EXISTS `" + table + "`")) {
                        current = table;
                        builders.computeIfAbsent(table, k -> new StringBuilder()).append(rawLine).append('\n');
                        break;
                    }
                }
            } else {
                if (line.startsWith(")")) {
                    StringBuilder sb = builders.get(current);
                    sb.append(rawLine).append('\n');
                    result.put(current, sb.toString());
                    current = null;
                } else {
                    builders.get(current).append(rawLine).append('\n');
                }
            }
        }
        List<String> missing = new ArrayList<>(wantedTables);
        missing.removeAll(result.keySet());
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Tables not found in SQL source: " + missing);
        }
        return result;
    }

    public static Map<String, String> loadCreateTables(Set<String> tables) {
        return extractCreateTables(readSqlFile(resolveDocsDir().resolve("qihang-erp.sql")), tables);
    }

    /** 把 MySQL CREATE TABLE 语句转换为 H2 MODE=MySQL 兼容的 DDL。 */
    public static String toH2CreateTable(String mysqlCreate, String tableName) {
        List<String> outLines = new ArrayList<>();
        outLines.add("DROP TABLE IF EXISTS `" + tableName + "`");
        // 去掉表名行及引擎尾行，保留列定义与主键/唯一键/索引
        String[] lines = mysqlCreate.split("\\R");
        List<String> body = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String s = lines[i].strip();
            if (s.startsWith(")")) break;
            if (s.isEmpty()) continue;
            body.add(s);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("CREATE TABLE `").append(tableName).append("` (\n");
        for (int i = 0; i < body.size(); i++) {
            String col = body.get(i);
            boolean isLast = (i == body.size() - 1);
            if (col.endsWith(",")) col = col.substring(0, col.length() - 1);
            // 非 PRIMARY/UNIQUE 的普通 KEY 索引不在 H2 CREATE TABLE 内联声明（避免类型不兼容），单独不建普通索引不影响约束与测试
            if (col.startsWith("KEY `")) {
                if (!isLast) {
                    // 去掉上一个逗号，把后续行正常衔接
                }
                continue;
            }
            col = col
                    .replaceAll("(?i)\\s+CHARACTER SET\\s+\\w+", "")
                    .replaceAll("(?i)\\s+COLLATE\\s+\\w+", "")
                    .replaceAll("(?i)\\s+USING\\s+BTREE", "")
                    .replaceAll("(?i)\\s+COMMENT\\s+'(?:''|[^'])*'", "")
                    .replaceAll("(?i)\\s+ON\\s+UPDATE\\s+CURRENT_TIMESTAMP", "")
                    .replaceAll("(?i)(?<!`)\\b(longtext|mediumtext|tinytext|text|json)\\b(?!`)", "VARCHAR(10000)")
                    .replaceAll("(?i)(?<!`)\\benum\\([^)]*\\)(?!`)", "VARCHAR(64)")
                    .replaceAll("b'([01])'", "$1")
                    .replaceAll("(?i)\\btinyint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                    .replaceAll("(?i)\\bint\\s*\\(\\s*\\d+\\s*\\)", "INT")
                    .replaceAll("(?i)\\bbigint\\s*\\(\\s*\\d+\\s*\\)", "BIGINT")
                    .replaceAll("(?i)\\bsmallint\\s*\\(\\s*\\d+\\s*\\)", "SMALLINT")
                    .replaceAll("(?i)\\bmediumint\\s*\\(\\s*\\d+\\s*\\)", "INT");
            if (col.toUpperCase().startsWith("PRIMARY KEY")) {
                // H2 支持 PRIMARY KEY (`id`)，保留
            }
            outLines.add("__ROW__" + col);
        }
        List<String> rows = new ArrayList<>();
        for (String o : outLines) {
            if (o.startsWith("__ROW__")) rows.add(o.substring(7));
        }
        sb.setLength(0);
        sb.append("CREATE TABLE `").append(tableName).append("` (\n");
        for (int i = 0; i < rows.size(); i++) {
            sb.append("  ").append(rows.get(i));
            if (i < rows.size() - 1) sb.append(',');
            sb.append('\n');
        }
        sb.append(')');
        return sb.toString();
    }

    public static void createTables(JdbcTemplate jdbc, String... tableNames) {
        Set<String> wanted = Set.of(tableNames);
        Map<String, String> raw = loadCreateTables(wanted);
        for (String table : tableNames) {
            String h2Sql = toH2CreateTable(raw.get(table), table);
            jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
            jdbc.execute(h2Sql);
        }
    }

    /** 从真实 DDL 中解析指定表的列元数据（供实体字段与 DDL 契约测试使用）。 */
    public static Map<String, Map<String, Object>> parseColumns(String mysqlCreateTable) {
        Map<String, Map<String, Object>> cols = new LinkedHashMap<>();
        for (String rawLine : mysqlCreateTable.split("\\R")) {
            String s = rawLine.strip();
            if (!s.startsWith("`")) continue;
            int end = s.indexOf('`', 1);
            if (end <= 1) continue;
            String name = s.substring(1, end);
            String rest = s.substring(end + 1).trim();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("type", rest.split("\\s+")[0]);
            meta.put("notNull", rest.toUpperCase().contains("NOT NULL"));
            meta.put("autoIncrement", rest.toUpperCase().contains("AUTO_INCREMENT"));
            cols.put(name, meta);
        }
        return cols;
    }
}
