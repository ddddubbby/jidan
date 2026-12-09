package com.egg.chanjet;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import com.egg.chanjet.ChanjetSettings.Mode;
import com.egg.chanjet.RealChanjetClient.TokenMode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

/**
 * 好生意连接缺项（多租户方案 7.1）：同步、回传在发请求之前就失败，原因里列出缺哪几项。
 * 1 号公司报环境变量名（在环境变量里补）；别家报平台连接设置里的叫法。回传缺项按“明确没发出去”处理。
 */
class MissingSettingsTest {

    static final String TENANT_HINT = "。请软件服务商在平台上填好这家公司的好生意连接后再试；这一次没有向好生意发出任何请求";

    RealChanjetClient client(ChanjetSettings s, boolean envNames) {
        return new RealChanjetClient(s, "http://127.0.0.1:9", Duration.ofSeconds(1), envNames, new ObjectMapper(),
                AuthStore.memory());
    }

    static ChanjetSettings settings(String appKey, String appSecret, String bookId, String certificate,
            String encryptKey, TokenMode tokenMode) {
        return new ChanjetSettings(Mode.REAL, appKey, appSecret, bookId, null, certificate, encryptKey, tokenMode);
    }

    @Test
    void 别家只填了appKey_同步报缺哪几项() {
        ChanjetSettings s = settings("app-x", null, null, null, null, null);
        assertThatThrownBy(() -> client(s, false).listProducts()).isInstanceOf(ChanjetException.class)
                .hasMessage("好生意连接未填：缺 appSecret、账套 ID、软证书（或 openToken）" + TENANT_HINT);
    }

    @Test
    void 别家缺项时回传按明确拒绝() {
        ChanjetSettings s = settings(null, "secret", "book", "cert", null, null);
        assertThatThrownBy(() -> client(s, false).addPurchaseStockIn("{}"))
                .isInstanceOf(ChanjetException.Rejected.class)
                .hasMessage("好生意连接未填：缺 appKey" + TENANT_HINT);
    }

    @Test
    void 别家用ticket方式_缺软证书与消息加解密密钥() {
        ChanjetSettings s = settings("app-x", "secret", "book", null, null, TokenMode.TICKET);
        assertThatThrownBy(() -> client(s, false).listVendors())
                .hasMessage("好生意连接未填：缺 软证书、消息加解密密钥" + TENANT_HINT);
    }

    @Test
    void 只有空白的项当没填() {
        ChanjetSettings s = settings("app-x", "  ", "book", "cert", null, null);
        assertThatThrownBy(() -> client(s, false).listCustomers())
                .hasMessage("好生意连接未填：缺 appSecret" + TENANT_HINT);
    }

    @Test
    void 一号公司报环境变量名() {
        ChanjetSettings s = settings(null, null, null, null, null, null);
        assertThatThrownBy(() -> client(s, true).listWarehouses())
                .hasMessage("还没有配置好生意的连接信息，缺少 CHANJET_APP_KEY、CHANJET_APP_SECRET、CHANJET_BOOK_ID、"
                        + "CHANJET_CERTIFICATE（或 CHANJET_OPEN_TOKEN）。在后端的环境变量里填好后重启服务，再重试；"
                        + "这一次没有向好生意发出任何请求");
    }
}
