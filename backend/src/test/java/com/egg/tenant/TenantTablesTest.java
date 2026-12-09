package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.egg.ScratchDb;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 每张表都要有 tenant_id（多租户方案 5.4）：多租户插件给每张不在白名单里的表拼 tenant_id 条件，
 * 以后新建表忘了这一列，这里就会失败。在新建的空库里迁到最新后查 information_schema（连库规则见 TenantDbTest）；
 * 没设 EGG_TEST_DB_URL 就跳过。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantTablesTest {

    @Test
    void 除白名单外每张表都有不可为空且没有默认值的tenant_id() {
        DriverManagerDataSource db = new DriverManagerDataSource(ScratchDb.create());
        Flyway.configure().dataSource(db).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(db);

        List<String> tables = jdbc.queryForList("SELECT LOWER(TABLE_NAME) FROM information_schema.TABLES"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'", String.class);
        assertThat(tables).contains("purchase_order", "account").containsAll(TenantConfig.SHARED_TABLES);

        Map<String, Map<String, Object>> tenantColumns = new java.util.HashMap<>();
        jdbc.queryForList("SELECT LOWER(TABLE_NAME) AS t, DATA_TYPE, IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND COLUMN_NAME = 'tenant_id'")
                .forEach(row -> tenantColumns.put((String) row.get("t"), row));

        List<String> business = tables.stream().filter(t -> !TenantConfig.SHARED_TABLES.contains(t)).toList();
        assertThat(tenantColumns.keySet()).as("缺 tenant_id 的表").containsAll(business);
        for (String t : business) {
            Map<String, Object> c = tenantColumns.get(t);
            assertThat(c.get("DATA_TYPE")).as(t).isEqualTo("bigint");
            assertThat(c.get("IS_NULLABLE")).as(t).isEqualTo("NO");
            assertThat(c.get("COLUMN_DEFAULT")).as(t + " 的 tenant_id 不能有默认值，插入时必须写明属于哪家").isNull();
        }
    }
}
