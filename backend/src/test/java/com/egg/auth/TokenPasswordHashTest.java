package com.egg.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.egg.auth.AuthService.Client;
import com.egg.common.ApiException;
import com.egg.common.ErrorCode;
import com.egg.common.Role;

import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 直接在库里改掉 password_hash 后，按旧密码签发的 token 要立即失效（多租户方案第 6 节）。
 * 这取决于 SQL，只能连库测：环境变量 EGG_TEST_DB_URL 给一个 JDBC 地址（账号密码写在地址参数里，
 * 例如 verify-egg 起的 MySQL 上单独建的空库），没设就跳过。测试会在那个库上跑 Flyway 迁移，临时建、删自己的账号。
 */
class TokenPasswordHashTest {

    static JdbcTemplate jdbc;
    static SqlSession session;
    static AuthService auth;

    final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();
    final List<String> phones = new ArrayList<>();

    @BeforeAll
    static void connect() {
        String url = System.getenv("EGG_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "没设 EGG_TEST_DB_URL，跳过连库测试");
        DriverManagerDataSource db = new DriverManagerDataSource(url);
        Flyway.configure().dataSource(db).load().migrate();
        jdbc = new JdbcTemplate(db);
        MybatisConfiguration cfg = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), db));
        // 线上每次调用各用一个会话；这里共用一个会话，要关掉跨语句的缓存，否则看不到测试里直接改库
        cfg.setLocalCacheScope(LocalCacheScope.STATEMENT);
        cfg.addMapper(AccountMapper.class);
        session = new MybatisSqlSessionFactoryBuilder().build(cfg).openSession(true);
        auth = new AuthService(session.getMapper(AccountMapper.class));
    }

    @AfterAll
    static void close() {
        if (session != null) {
            session.close();
        }
    }

    @AfterEach
    void deleteAccounts() {
        phones.forEach(p -> jdbc.update("DELETE FROM account WHERE phone = ?", p));
    }

    @Test
    void 没改库时重复登录拿到同一个token_APP磅秤员照常认得出() {
        String phone = account(Role.SCALE, "scale-pass");

        String first = auth.login(phone, "scale-pass", Client.APP).token();
        String again = auth.login(phone, "scale-pass", Client.APP).token();

        assertThat(again).isEqualTo(first);
        assertThat(auth.byToken(first).role()).isEqualTo(Role.SCALE);
    }

    @Test
    void 直接改库换密码后旧token立即失效() {
        String phone = account(Role.ADMIN, "old-pass");
        String token = auth.login(phone, "old-pass", Client.WEB).token();
        assertThat(auth.byToken(token)).isNotNull();

        setPasswordInDb(phone, "new-pass");

        assertThat(auth.byToken(token)).isNull();
    }

    @Test
    void 直接改库换密码后旧密码登录失败_新密码登录拿到新token() {
        String phone = account(Role.ADMIN, "old-pass");
        String old = auth.login(phone, "old-pass", Client.WEB).token();

        setPasswordInDb(phone, "new-pass");

        assertThatThrownBy(() -> auth.login(phone, "old-pass", Client.WEB))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code).isEqualTo(ErrorCode.BAD_CREDENTIALS));
        String fresh = auth.login(phone, "new-pass", Client.WEB).token();
        assertThat(fresh).isNotEqualTo(old);
        assertThat(auth.byToken(fresh)).isNotNull();
        assertThat(auth.byToken(old)).isNull();
    }

    private String account(Role role, String password) {
        String phone = "199" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
        jdbc.update("INSERT INTO account (tenant_id, name, phone, password_hash, role, enabled) VALUES (1, ?, ?, ?, ?, 1)",
                "测试" + role, phone, bcrypt.encode(password), role.name());
        phones.add(phone);
        return phone;
    }

    /** 维护者直接改库的做法：只换 password_hash，别的列不动。 */
    private void setPasswordInDb(String phone, String password) {
        jdbc.update("UPDATE account SET password_hash = ? WHERE phone = ?", bcrypt.encode(password), phone);
    }
}
