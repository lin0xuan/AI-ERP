package com.aierp.erp.testutil;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Java 集成测试的数据库隔离护栏：与 evaluation/regression/test-guard.ps1 保持同一规则。
 * 任何测试通过环境变量指向 MySQL 时，都必须统一拒绝本地 3306 日常实例与非法库名。
 */
public final class TestDbUrlGuard {
    private static final Pattern URL = Pattern.compile("^jdbc:mysql://(127\\.0\\.0\\.1|localhost):(\\d+)/([A-Za-z0-9_\\-]+)(?:\\?.*)?$");

    private TestDbUrlGuard() {}

    public static void requireIsolated(String url, String expectedDatabase) {
        if (url == null || url.isBlank()) return;
        Matcher m = URL.matcher(url);
        if (!m.matches()) {
            throw new IllegalStateException("仅允许本机独立测试库连接（127.0.0.1/localhost:<非3306>/" + expectedDatabase + "）：" + url);
        }
        int port = Integer.parseInt(m.group(2));
        String database = m.group(3);
        if (port == 3306) {
            throw new IllegalStateException("禁止连接本地 3306 日常业务实例：" + url);
        }
        if (!expectedDatabase.equals(database)) {
            throw new IllegalStateException("测试仅允许独立数据库 " + expectedDatabase + "（当前 " + database + "）");
        }
    }
}