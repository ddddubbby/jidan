package com.egg.chanjet;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import com.egg.chanjet.RealChanjetClient.TokenMode;

/**
 * 一家公司的好生意连接设置，与表 tenant_chanjet 的列一一对应（多租户方案 7.1）；环境变量 CHANJET_* 也装成这个形状。
 * 没填的项为 null：进来时去掉首尾空白，空串当没填。mode、tokenMode 为 null 表示没单独设，由
 * {@link TenantChanjetSettings#effective} 补上。
 */
public record ChanjetSettings(Mode mode, String appKey, String appSecret, String bookId, String openToken,
        String certificate, String encryptKey, TokenMode tokenMode) {

    public enum Mode {
        FAKE, REAL;

        /** 空当没设；不认识的值抛 {@link IllegalArgumentException}，message 给人看。 */
        public static Mode parse(String s) {
            if (s == null || s.isBlank()) {
                return null;
            }
            return switch (s.strip().toLowerCase(Locale.ROOT)) {
                case "fake" -> FAKE;
                case "real" -> REAL;
                default -> throw new IllegalArgumentException("好生意模式 " + s + " 不认识，只能是 fake 或 real");
            };
        }
    }

    /** 可能缺的几项：平台页面上的叫法、1 号公司对应的环境变量、库里的列宽。 */
    public enum Field {
        APP_KEY("appKey", "CHANJET_APP_KEY", 100, ChanjetSettings::appKey),
        APP_SECRET("appSecret", "CHANJET_APP_SECRET", 200, ChanjetSettings::appSecret),
        BOOK_ID("账套 ID", "CHANJET_BOOK_ID", 50, ChanjetSettings::bookId),
        OPEN_TOKEN("openToken", "CHANJET_OPEN_TOKEN", 2540, ChanjetSettings::openToken),
        CERTIFICATE("软证书", "CHANJET_CERTIFICATE", 2000, ChanjetSettings::certificate),
        ENCRYPT_KEY("消息加解密密钥", "CHANJET_ENCRYPT_KEY", 100, ChanjetSettings::encryptKey);

        public final String label;
        public final String env;
        final int maxLength;
        final Function<ChanjetSettings, String> value;

        Field(String label, String env, int maxLength, Function<ChanjetSettings, String> value) {
            this.label = label;
            this.env = env;
            this.maxLength = maxLength;
            this.value = value;
        }
    }

    static final ChanjetSettings NONE = new ChanjetSettings(null, null, null, null, null, null, null, null);

    public ChanjetSettings {
        appKey = trimmed(appKey);
        appSecret = trimmed(appSecret);
        bookId = trimmed(bookId);
        openToken = trimmed(openToken);
        certificate = trimmed(certificate);
        encryptKey = trimmed(encryptKey);
    }

    /** 空当没设，其余照 {@link TokenMode#parse}。 */
    static TokenMode parseTokenMode(String s) {
        return s == null || s.isBlank() ? null : TokenMode.parse(s);
    }

    /** 这一条没填的项取 fallback 的。 */
    ChanjetSettings orElse(ChanjetSettings fallback) {
        return new ChanjetSettings(or(mode, fallback.mode), or(appKey, fallback.appKey),
                or(appSecret, fallback.appSecret), or(bookId, fallback.bookId), or(openToken, fallback.openToken),
                or(certificate, fallback.certificate), or(encryptKey, fallback.encryptKey),
                or(tokenMode, fallback.tokenMode));
    }

    /** openToken 实际怎么取：没设按 auto，auto 按填了哪几项推定（见 {@link RealChanjetClient} 类注释）。 */
    TokenMode resolvedTokenMode() {
        return switch (tokenMode == null ? TokenMode.AUTO : tokenMode) {
            case TICKET -> TokenMode.TICKET;
            case CERTIFICATE -> TokenMode.CERTIFICATE;
            case STATIC -> TokenMode.STATIC;
            case AUTO -> certificate == null ? (encryptKey == null ? TokenMode.STATIC : TokenMode.TICKET)
                    : (encryptKey == null ? TokenMode.CERTIFICATE : TokenMode.TICKET);
        };
    }

    /** 真实模式下同步、回传还缺的项（服务器地址不在这里）；name 决定每一项怎么称呼。 */
    List<String> missing(Function<Field, String> name) {
        List<String> out = new ArrayList<>();
        for (Field f : List.of(Field.APP_KEY, Field.APP_SECRET, Field.BOOK_ID)) {
            if (f.value.apply(this) == null) {
                out.add(name.apply(f));
            }
        }
        TokenMode set = tokenMode == null ? TokenMode.AUTO : tokenMode;
        if (resolvedTokenMode() == TokenMode.TICKET) {
            if (certificate == null) {
                out.add(name.apply(Field.CERTIFICATE));
            }
            if (encryptKey == null) {
                out.add(name.apply(Field.ENCRYPT_KEY));
            }
        } else if (set == TokenMode.CERTIFICATE && certificate == null) {
            out.add(name.apply(Field.CERTIFICATE));
        } else if (set == TokenMode.STATIC && openToken == null) {
            out.add(name.apply(Field.OPEN_TOKEN));
        } else if (set == TokenMode.AUTO && certificate == null && openToken == null) {
            out.add(name.apply(Field.CERTIFICATE) + "（或 " + name.apply(Field.OPEN_TOKEN) + "）");
        }
        return out;
    }

    private static <T> T or(T a, T b) {
        return a != null ? a : b;
    }

    private static String trimmed(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
