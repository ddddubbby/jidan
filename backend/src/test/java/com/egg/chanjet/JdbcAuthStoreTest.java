package com.egg.chanjet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import com.egg.ScratchDb;
import com.egg.chanjet.AuthStore.State;
import com.egg.tenant.TenantContext;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 好生意换票状态 V8 起每家公司一行（多租户方案 5.2、7.2），一行只装一个应用（app_key）的状态。
 * 换了 appKey 以后，新应用的 appTicket 或 token 写进这一行时，旧应用留下的另一半作废：
 * 新应用读不到旧应用的 token，会拿自己的 appTicket 去换。连库测（规则见 TenantDbTest），没设 EGG_TEST_DB_URL 就跳过。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class JdbcAuthStoreTest {

    static JdbcTemplate jdbc;
    static JdbcAuthStore store;

    final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    final Instant accessUntil = now.plus(2, ChronoUnit.HOURS);
    final Instant refreshUntil = now.plus(30, ChronoUnit.DAYS);

    @BeforeAll
    static void connect() {
        DriverManagerDataSource db = new DriverManagerDataSource(ScratchDb.create());
        Flyway.configure().dataSource(db).load().migrate();
        jdbc = new JdbcTemplate(db);
        store = new JdbcAuthStore(jdbc);
    }

    @BeforeEach
    void emptyRow() {
        jdbc.update("DELETE FROM chanjet_auth");
    }

    @Test
    void 换了appKey后新应用的第一张appTicket到达_读不到旧应用的token() {
        TenantContext.run(1, () -> {
            store.saveTicket("old-app", "ticket-old", now);
            store.saveToken("old-app", "access-old", accessUntil, "refresh-old", refreshUntil);

            store.saveTicket("new-app", "ticket-new", now);

            assertThat(store.load("new-app")).isEqualTo(new State("ticket-new", now, null, null, null, null));
            assertThat(store.load("old-app")).isEqualTo(State.EMPTY);
        });
    }

    @Test
    void 换了appKey后新应用先存下token_旧应用的appTicket不算新应用的() {
        TenantContext.run(1, () -> {
            store.saveTicket("old-app", "ticket-old", now);

            store.saveToken("new-app", "access-new", accessUntil, "refresh-new", refreshUntil);

            assertThat(store.load("new-app"))
                    .isEqualTo(new State(null, null, "access-new", accessUntil, "refresh-new", refreshUntil));
        });
    }

    @Test
    void 同一个appKey再推来appTicket_已换到的token照留() {
        Instant later = now.plus(10, ChronoUnit.MINUTES);
        TenantContext.run(1, () -> {
            store.saveTicket("app", "ticket-1", now);
            store.saveToken("app", "access", accessUntil, "refresh", refreshUntil);

            store.saveTicket("app", "ticket-2", later);

            assertThat(store.load("app"))
                    .isEqualTo(new State("ticket-2", later, "access", accessUntil, "refresh", refreshUntil));
        });
    }
}
