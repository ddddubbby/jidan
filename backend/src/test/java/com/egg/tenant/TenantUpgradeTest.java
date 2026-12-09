package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.egg.ScratchDb;
import com.egg.auth.AccountMapper;
import com.egg.auth.AuthService;
import com.egg.auth.AuthService.Client;
import com.egg.chanjet.JdbcAuthStore;
import com.egg.common.CurrentUser;
import com.egg.common.Role;

import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 已经在用的库升级到 V8（多租户方案 4.3、MT-1 验收）：原有数据都归 1 号公司，原来发出去的 token 照常能用，
 * 好生意编码改为每家各自唯一。在新建的空库里只迁到 V7、写一批 V7 时代的数据，再迁到最新（连库规则见 TenantDbTest）。
 * 没设 EGG_TEST_DB_URL 就跳过。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantUpgradeTest {

    final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(4);

    @Test
    void 只跑到V7的库升级后原有数据都属于1号公司_原有token仍有效() {
        DriverManagerDataSource db = new DriverManagerDataSource(ScratchDb.create());
        Flyway.configure().dataSource(db).target("7").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(db);

        String adminHash = bcrypt.encode("admin-pass");
        jdbc.update("INSERT INTO account (name, phone, password_hash, role, enabled, token, token_pwd_hash)"
                + " VALUES ('王会计', '17700000001', ?, 'ADMIN', 1, 'issued-before-upgrade', ?)", adminHash, adminHash);
        jdbc.update("INSERT INTO account (name, phone, password_hash, role, enabled) VALUES ('刘师傅', '17700000002', ?, 'SCALE', 0)",
                bcrypt.encode("scale-pass"));
        jdbc.update("INSERT INTO product (hs_code, name) VALUES ('SP0001', '粉蛋')");
        jdbc.update("INSERT INTO vendor (hs_code, name) VALUES ('GYS0001', '李四')");
        jdbc.update("INSERT INTO vendor_phone (vendor_id, phone, tail4) SELECT id, '13603511234', '1234' FROM vendor");
        jdbc.update("INSERT INTO spec (name, egg_count, std_net_jin) VALUES ('360枚/箱', 360, 90)");
        jdbc.update("INSERT INTO `option` (opt_key, opt_value) VALUES ('round.mode', 'floor')");
        jdbc.update("INSERT INTO batch_seq (biz_date, last_seq) VALUES ('2026-12-01', 7)");
        // 换过 appKey 的库：每个 appKey 一行，升级后主键改成 tenant_id，只留最近更新的一行
        jdbc.update("INSERT INTO chanjet_auth (app_key, app_ticket, updated_at) VALUES ('old-app', 't-old', '2026-01-01 00:00:00')");
        jdbc.update("INSERT INTO chanjet_auth (app_key, app_ticket, access_token, access_until, refresh_token, refresh_until,"
                + " updated_at) VALUES ('new-app', 't-new', 'access-new', '2099-01-01 00:00:00', 'refresh-new',"
                + " '2099-01-01 00:00:00', '2026-06-01 00:00:00')");
        Map<String, Integer> before = rowCounts(jdbc);

        Flyway.configure().dataSource(db).load().migrate();

        assertThat(jdbc.queryForMap("SELECT id, name, enabled FROM tenant"))
                .containsEntry("name", "默认公司").containsEntry("enabled", true);
        Map<String, Integer> after = rowCounts(jdbc);
        before.forEach((table, rows) -> {
            if (table.equals("chanjet_auth")) {
                return;
            }
            assertThat(after.get(table)).as(table + " 的行数").isEqualTo(rows);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "` WHERE tenant_id <> 1", Integer.class))
                    .as(table + " 都归 1 号公司").isZero();
        });
        assertThat(jdbc.queryForList("SELECT app_ticket FROM chanjet_auth WHERE tenant_id = 1", String.class))
                .containsExactly("t-new");
        // 留下的这一行不是现在配置的应用（例如 appKey 又改回了 old-app）：读不到它；old-app 推来新票后也带不出 new-app 的 token
        JdbcAuthStore chanjetAuth = new JdbcAuthStore(jdbc);
        TenantContext.run(1, () -> {
            assertThat(chanjetAuth.load("old-app").appTicket()).isNull();
            assertThat(chanjetAuth.load("old-app").accessToken()).isNull();
            chanjetAuth.saveTicket("old-app", "t-old-2", Instant.now());
            assertThat(chanjetAuth.load("old-app").accessToken()).isNull();
            assertThat(chanjetAuth.load("old-app").refreshToken()).isNull();
        });

        try (SqlSession session = mybatis(db)) {
            AuthService auth = new AuthService(session.getMapper(AccountMapper.class));
            CurrentUser me = auth.byToken("issued-before-upgrade");
            assertThat(me).isNotNull();
            assertThat(me.role()).isEqualTo(Role.ADMIN);
            assertThat(me.tenantId()).isEqualTo(1);
            assertThat(auth.login("17700000001", "admin-pass", Client.WEB).token())
                    .as("升级后重新登录拿到的还是原来那个 token，各设备不用重新登录").isEqualTo("issued-before-upgrade");
        }

        // 好生意编码改为每家各自唯一：第二家可以有 SP0001，同一家仍不能重复
        jdbc.update("INSERT INTO tenant (id, name) VALUES (2, '第二家')");
        jdbc.update("INSERT INTO product (tenant_id, hs_code, name) VALUES (2, 'SP0001', '粉蛋')");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO product (tenant_id, hs_code, name) VALUES (1, 'SP0001', '重复')"))
                .isInstanceOf(DuplicateKeyException.class);
        jdbc.update("INSERT INTO batch_seq (tenant_id, biz_date, last_seq) VALUES (2, '2026-12-01', 1)");
    }

    /** 当前库里每张表的行数，不含 Flyway 自己的表。 */
    static Map<String, Integer> rowCounts(JdbcTemplate jdbc) {
        Map<String, Integer> out = new LinkedHashMap<>();
        List<String> tables = jdbc.queryForList("SELECT TABLE_NAME FROM information_schema.TABLES"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE' AND TABLE_NAME <> 'flyway_schema_history'",
                String.class);
        for (String t : tables) {
            out.put(t, jdbc.queryForObject("SELECT COUNT(*) FROM `" + t + "`", Integer.class));
        }
        return out;
    }

    static SqlSession mybatis(DriverManagerDataSource db) {
        MybatisConfiguration cfg = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), db));
        cfg.addMapper(AccountMapper.class);
        return new MybatisSqlSessionFactoryBuilder().build(cfg).openSession(true);
    }
}
