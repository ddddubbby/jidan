package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import com.egg.ScratchDb;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * V8 的两份脚本（多租户方案 4.3）：Flyway 执行 {@code db/migration/} 的，现场 MySQL 5.5 关了 Flyway，
 * 手工执行 {@code static/} 的同名副本。手工执行时 mysql 客户端的默认字符集可能是 latin1，
 * 脚本里的中文（“默认公司”、表与列的注释）不能因此存成双重编码。
 */
class TenantScriptTest {

    static final String DEFAULT_TENANT_HEX = "E9BB98E8AEA4E585ACE58FB8";

    @Test
    void V4起static副本与Flyway的脚本一字不差() throws IOException {
        Resource[] scripts = new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*.sql");
        assertThat(scripts).isNotEmpty();
        for (Resource flyway : scripts) {
            String name = flyway.getFilename();
            if (Integer.parseInt(name.substring(1, name.indexOf("__"))) >= 4) {
                assertThat(new ClassPathResource("static/" + name).getContentAsByteArray()).as(name)
                        .isEqualTo(flyway.getContentAsByteArray());
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
    void 客户端字符集是latin1时手工执行V8_默认公司照样存成utf8mb4() throws SQLException {
        DriverManagerDataSource db = new DriverManagerDataSource(ScratchDb.create());
        Flyway.configure().dataSource(db).target("7").load().migrate();

        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            // 驱动照旧发 UTF-8 字节、服务器按 latin1 理解，与 mysql --default-character-set=latin1 执行脚本一样
            st.execute("SET NAMES latin1");
            ScriptUtils.executeSqlScript(c, new EncodedResource(new ClassPathResource("static/V8__tenant.sql"),
                    StandardCharsets.UTF_8));
        }

        assertThat(new JdbcTemplate(db).queryForObject("SELECT HEX(name) FROM tenant WHERE id = 1", String.class))
                .isEqualTo(DEFAULT_TENANT_HEX);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
    void Flyway执行V8_默认公司是utf8mb4() {
        DriverManagerDataSource db = new DriverManagerDataSource(ScratchDb.create());
        Flyway.configure().dataSource(db).load().migrate();

        assertThat(new JdbcTemplate(db).queryForObject("SELECT HEX(name) FROM tenant WHERE id = 1", String.class))
                .isEqualTo(DEFAULT_TENANT_HEX);
    }
}
