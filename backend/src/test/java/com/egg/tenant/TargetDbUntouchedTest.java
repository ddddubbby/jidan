package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 连库测试不改 EGG_TEST_DB_URL 写的那个库（规则见 {@link TenantDbTest}）。审查时有人把它指向演示库，
 * 升级测试第一步的 Flyway.clean() 把演示库的单据全清掉了；同事很可能把它指向真实的库。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TargetDbUntouchedTest {

    @Test
    void 跑完升级测试与表覆盖测试_地址里那个库的表与行数不变() {
        JdbcTemplate target = new JdbcTemplate(new DriverManagerDataSource(System.getenv("EGG_TEST_DB_URL")));
        Map<String, Integer> before = TenantUpgradeTest.rowCounts(target);

        new TenantUpgradeTest().只跑到V7的库升级后原有数据都属于1号公司_原有token仍有效();
        new TenantTablesTest().除白名单外每张表都有不可为空且没有默认值的tenant_id();

        assertThat(TenantUpgradeTest.rowCounts(target)).isEqualTo(before);
    }
}
