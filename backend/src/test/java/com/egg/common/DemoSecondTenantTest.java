package com.egg.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.egg.ScratchDb;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 演示数据的第二家公司（多租户方案第 10 节）：空库启动建两家，重启不重复建，平台上改了名也不再建一家。
 * 每次 new 一个 {@link DemoDataSeeder} 就是一次启动。连库规则见 TenantDbTest，没设 EGG_TEST_DB_URL 就跳过。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class DemoSecondTenantTest {

    private static final List<String> TABLES = List.of("tenant", "tenant_chanjet", "platform_admin", "account", "product",
            "vendor", "vendor_phone", "warehouse", "spec", "tare_box", "base_price", "pricing_rule", "purchase_order");

    @Test
    void 空库建两家_重启与改名后都不重复建() {
        DriverManagerDataSource db = new DriverManagerDataSource(ScratchDb.create());
        Flyway.configure().dataSource(db).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(db);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(db));

        assertThat(new DemoDataSeeder(jdbc, tx).seedIfEmpty()).isTrue();

        long second = jdbc.queryForObject("SELECT id FROM tenant WHERE name = '演示公司二'", Long.class);
        assertThat(jdbc.queryForMap("SELECT mode, book_id FROM tenant_chanjet WHERE tenant_id = ?", second))
                .containsEntry("mode", "fake").containsEntry("book_id", "演示公司二 2026");
        assertThat(jdbc.queryForList("SELECT CONCAT(role, ' ', phone) FROM account WHERE tenant_id = ? ORDER BY role", String.class, second))
                .containsExactly("ADMIN 13900004444", "SCALE 13900005555");
        assertThat(jdbc.queryForList("SELECT tenant_id FROM product WHERE hs_code = 'SP0001' ORDER BY tenant_id", Long.class))
                .as("同一个商品编码两家各一行").containsExactly(1L, second);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pricing_rule WHERE tenant_id = ?", Integer.class, second)).isEqualTo(1);
        List<Integer> afterFirst = counts(jdbc);

        assertThat(new DemoDataSeeder(jdbc, tx).seedIfEmpty()).as("重启").isFalse();
        assertThat(counts(jdbc)).isEqualTo(afterFirst);

        jdbc.update("UPDATE tenant SET name = '平台上改过的名称' WHERE id = ?", second);
        assertThat(new DemoDataSeeder(jdbc, tx).seedIfEmpty()).as("改名后重启").isFalse();
        assertThat(counts(jdbc)).isEqualTo(afterFirst);
    }

    private static List<Integer> counts(JdbcTemplate jdbc) {
        return TABLES.stream().map(t -> jdbc.queryForObject("SELECT COUNT(*) FROM " + t, Integer.class)).toList();
    }
}
