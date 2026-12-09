package com.egg.chanjet;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.egg.chanjet.ChanjetSettings.Field;
import com.egg.chanjet.ChanjetSettings.Mode;
import com.egg.chanjet.RealChanjetClient.TokenMode;
import com.egg.common.ApiException;
import com.egg.tenant.TenantContext;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 每家公司的好生意连接设置（表 tenant_chanjet，多租户方案 7.1）。每次都读库，不缓存。
 * <ul>
 * <li>1 号公司没填的项用环境变量 CHANJET_*，所以升级前只配了环境变量的部署不用改。</li>
 * <li>别家只有模式跟随 CHANJET_MODE，其余缺就是缺，同步与回传时报“好生意连接未填：缺 …”。</li>
 * </ul>
 * tenant_chanjet 不分公司（不经多租户插件），这里按 tenant_id 手工取。{@link #view} 与 {@link #save} 给平台后台（MT-6）用，
 * 调用方先确认这家公司存在。
 */
@Service
public class TenantChanjetSettings {

    /**
     * 平台页面上一家公司的好生意连接：密钥类（appSecret、openToken、软证书、消息加解密密钥）只说填了没有，不给原值。
     * mode、tokenMode 为空表示没单独设：mode 跟随 CHANJET_MODE；tokenMode 在 1 号公司跟随 CHANJET_TOKEN_MODE，别家按 auto。
     *
     * @param missing 按现在的设置，真实模式下同步、回传还缺的项（1 号公司已算上环境变量）；空表示填齐了，模拟模式什么都不缺
     */
    public record View(String mode, String tokenMode, String appKey, String bookId, boolean appSecretFilled,
            boolean openTokenFilled, boolean certificateFilled, boolean encryptKeyFilled, List<String> missing) {
    }

    /**
     * 平台页面提交的一家公司的好生意连接。各项去掉首尾空白，空串存成没填。
     * 密钥类四项（appSecret、openToken、certificate、encryptKey）为 null 时不改：页面读不到原值，没动的格子就不带。
     */
    public record Form(String mode, String tokenMode, String appKey, String bookId, String appSecret,
            String openToken, String certificate, String encryptKey) {
    }

    /** 推送分发用（7.2）：这家实际用的 appKey 与消息加解密密钥，没填为 null。 */
    record PushKeys(long tenantId, String appKey, String encryptKey) {
    }

    private static final String COLUMNS =
            "mode, app_key, app_secret, book_id, open_token, certificate, encrypt_key, token_mode";

    private final JdbcTemplate jdbc;
    /** 环境变量 CHANJET_*：1 号公司的后备，mode 是各家的后备。 */
    private final ChanjetSettings env;

    public TenantChanjetSettings(JdbcTemplate jdbc, @Value("${egg.chanjet.mode:fake}") String mode,
            @Value("${egg.chanjet.app-key:}") String appKey, @Value("${egg.chanjet.app-secret:}") String appSecret,
            @Value("${egg.chanjet.book-id:}") String bookId, @Value("${egg.chanjet.open-token:}") String openToken,
            @Value("${egg.chanjet.certificate:}") String certificate,
            @Value("${egg.chanjet.encrypt-key:}") String encryptKey,
            @Value("${egg.chanjet.token-mode:auto}") String tokenMode) {
        this.jdbc = jdbc;
        // 写错了启动就失败，与改版前一样
        this.env = new ChanjetSettings(Objects.requireNonNullElse(Mode.parse(mode), Mode.FAKE), appKey, appSecret,
                bookId, openToken, certificate, encryptKey, TokenMode.parse(tokenMode));
    }

    /** tenant_chanjet 里这家的一行；没有这一行时各项为空。 */
    ChanjetSettings row(long tenantId) {
        List<ChanjetSettings> rows = jdbc.query("SELECT " + COLUMNS + " FROM tenant_chanjet WHERE tenant_id = ?",
                (rs, i) -> settings(rs), tenantId);
        return rows.isEmpty() ? ChanjetSettings.NONE : rows.get(0);
    }

    /** 这家实际用的设置：1 号公司没填的项用环境变量；别家只有 mode 跟随环境变量。mode 一定有值。 */
    ChanjetSettings effective(long tenantId, ChanjetSettings row) {
        return row.orElse(tenantId == TenantContext.DEFAULT_TENANT ? env
                : new ChanjetSettings(env.mode(), null, null, null, null, null, null, null));
    }

    /** 每家公司实际用的 appKey 与消息加解密密钥，好生意推送分发用（7.2）。 */
    List<PushKeys> pushKeys() {
        return jdbc.query("SELECT t.id, c.app_key, c.encrypt_key FROM tenant t"
                + " LEFT JOIN tenant_chanjet c ON c.tenant_id = t.id ORDER BY t.id", (rs, i) -> {
                    long id = rs.getLong(1);
                    ChanjetSettings s = effective(id, new ChanjetSettings(null, rs.getString(2), null, null, null,
                            null, rs.getString(3), null));
                    return new PushKeys(id, s.appKey(), s.encryptKey());
                });
    }

    public View view(long tenantId) {
        ChanjetSettings row = row(tenantId);
        ChanjetSettings eff = effective(tenantId, row);
        return new View(lower(row.mode()), lower(row.tokenMode()), row.appKey(), row.bookId(), row.appSecret() != null,
                row.openToken() != null, row.certificate() != null, row.encryptKey() != null,
                eff.mode() == Mode.REAL ? eff.missing(f -> f.label) : List.of());
    }

    /** 整行覆盖写入；不认识的模式、超长的项回 400，库里不动。 */
    public View save(long tenantId, Form f) {
        ChanjetSettings old = row(tenantId);
        ChanjetSettings s;
        try {
            s = new ChanjetSettings(Mode.parse(f.mode()), f.appKey(), keep(f.appSecret(), old.appSecret()), f.bookId(),
                    keep(f.openToken(), old.openToken()), keep(f.certificate(), old.certificate()),
                    keep(f.encryptKey(), old.encryptKey()), ChanjetSettings.parseTokenMode(f.tokenMode()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw ApiException.invalid(e.getMessage());
        }
        for (Field field : Field.values()) {
            String v = field.value.apply(s);
            if (v != null && v.length() > field.maxLength) {
                throw ApiException.invalid(field.label + "太长了，最多 " + field.maxLength + " 个字符");
            }
        }
        jdbc.update("INSERT INTO tenant_chanjet (tenant_id, " + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE mode = VALUES(mode), app_key = VALUES(app_key),"
                + " app_secret = VALUES(app_secret), book_id = VALUES(book_id), open_token = VALUES(open_token),"
                + " certificate = VALUES(certificate), encrypt_key = VALUES(encrypt_key), token_mode = VALUES(token_mode)",
                tenantId, lower(s.mode()), s.appKey(), s.appSecret(), s.bookId(), s.openToken(), s.certificate(),
                s.encryptKey(), lower(s.tokenMode()));
        return view(tenantId);
    }

    private static ChanjetSettings settings(ResultSet rs) throws SQLException {
        return new ChanjetSettings(Mode.parse(rs.getString(1)), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), ChanjetSettings.parseTokenMode(rs.getString(8)));
    }

    private static String keep(String submitted, String old) {
        return submitted == null ? old : submitted;
    }

    private static String lower(Enum<?> e) {
        return e == null ? null : e.name().toLowerCase(Locale.ROOT);
    }
}
