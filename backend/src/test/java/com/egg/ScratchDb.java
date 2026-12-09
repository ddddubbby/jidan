package com.egg;

import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 连库测试从这里取库，规则写在 {@code com.egg.tenant.TenantDbTest} 的类注释里：
 * 借 EGG_TEST_DB_URL 的服务器与账号新建一个随机名的空库，JVM 退出时删掉；地址里写的那个库不连。
 */
public final class ScratchDb {

    private static final Pattern URL = Pattern.compile("(jdbc:mysql://[^/?]+/)[^?]*(\\?.*)?");

    private ScratchDb() {
    }

    /** 新建一个空库，返回它的 JDBC 地址：与 EGG_TEST_DB_URL 只差库名。 */
    public static String create() {
        Matcher m = URL.matcher(System.getenv("EGG_TEST_DB_URL"));
        if (!m.matches()) {
            throw new IllegalStateException("EGG_TEST_DB_URL 要写成 jdbc:mysql://主机:端口/库名?参数");
        }
        String params = m.group(2) == null ? "" : m.group(2);
        JdbcTemplate server = new JdbcTemplate(new DriverManagerDataSource(m.group(1) + params));
        String name = "eggtest_" + Long.toString(ThreadLocalRandom.current().nextLong(Long.MAX_VALUE), 36);
        try {
            server.execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4");
        } catch (DataAccessException e) {
            throw new IllegalStateException("连库测试要在 EGG_TEST_DB_URL 的服务器上建库、删库，这个账号做不了", e);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.execute("DROP DATABASE `" + name + "`")));
        return m.group(1) + name + params;
    }
}
