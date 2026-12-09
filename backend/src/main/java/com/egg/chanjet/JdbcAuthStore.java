package com.egg.chanjet;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import com.egg.tenant.TenantContext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@link AuthStore} 存在表 {@code chanjet_auth} 里，每家公司一行（V8 起主键是 tenant_id），只覆盖。
 * 不经 MyBatis，多租户插件管不到，按 {@link TenantContext} 手工带 tenant_id（多租户方案 5.2）。
 * 一行只装一个应用的状态，app_key 记是哪个：读、清只认当前 appKey 的行；换了 appKey 后写入 appTicket 或 token 时，
 * 旧应用留下的另一半一起清掉，新应用不会拿旧应用的 token 去调接口。
 */
@Component
public class JdbcAuthStore implements AuthStore {

    private final JdbcTemplate jdbc;

    public JdbcAuthStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public State load(String appKey) {
        List<State> rows = jdbc.query("SELECT app_ticket, ticket_at, access_token, access_until, refresh_token, refresh_until"
                + " FROM chanjet_auth WHERE tenant_id = ? AND app_key = ?",
                (rs, i) -> new State(rs.getString(1), instant(rs.getTimestamp(2)), rs.getString(3),
                        instant(rs.getTimestamp(4)), rs.getString(5), instant(rs.getTimestamp(6))),
                TenantContext.current(), appKey);
        return rows.isEmpty() ? State.EMPTY : rows.get(0);
    }

    /** MySQL 按书写顺序赋值，后面的赋值看到的是前面改过的值，所以先按旧的 app_key 清另一半，最后才改 app_key。 */
    @Override
    public void saveTicket(String appKey, String appTicket, Instant at) {
        jdbc.update("INSERT INTO chanjet_auth (tenant_id, app_key, app_ticket, ticket_at) VALUES (?, ?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE"
                + " access_token = IF(app_key = VALUES(app_key), access_token, NULL),"
                + " access_until = IF(app_key = VALUES(app_key), access_until, NULL),"
                + " refresh_token = IF(app_key = VALUES(app_key), refresh_token, NULL),"
                + " refresh_until = IF(app_key = VALUES(app_key), refresh_until, NULL),"
                + " app_key = VALUES(app_key), app_ticket = VALUES(app_ticket), ticket_at = VALUES(ticket_at)",
                TenantContext.current(), appKey, appTicket, ts(at));
    }

    @Override
    public void clearTicket(String appKey) {
        jdbc.update("UPDATE chanjet_auth SET app_ticket = NULL, ticket_at = NULL WHERE tenant_id = ? AND app_key = ?",
                TenantContext.current(), appKey);
    }

    /** 同 {@link #saveTicket}：先按旧的 app_key 清 appTicket，最后才改 app_key。 */
    @Override
    public void saveToken(String appKey, String accessToken, Instant accessUntil, String refreshToken, Instant refreshUntil) {
        jdbc.update("INSERT INTO chanjet_auth (tenant_id, app_key, access_token, access_until, refresh_token, refresh_until)"
                + " VALUES (?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE"
                + " app_ticket = IF(app_key = VALUES(app_key), app_ticket, NULL),"
                + " ticket_at = IF(app_key = VALUES(app_key), ticket_at, NULL),"
                + " app_key = VALUES(app_key), access_token = VALUES(access_token), access_until = VALUES(access_until),"
                + " refresh_token = VALUES(refresh_token), refresh_until = VALUES(refresh_until)",
                TenantContext.current(), appKey, accessToken, ts(accessUntil), refreshToken, ts(refreshUntil));
    }

    @Override
    public void clearAccess(String appKey) {
        jdbc.update("UPDATE chanjet_auth SET access_token = NULL, access_until = NULL WHERE tenant_id = ? AND app_key = ?",
                TenantContext.current(), appKey);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
