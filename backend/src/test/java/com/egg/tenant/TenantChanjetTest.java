package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

import com.egg.auth.AuthService.Client;
import com.egg.chanjet.ChanjetClients;
import com.egg.chanjet.FakeChanjetClient;
import com.egg.chanjet.TenantChanjetSettings;
import com.egg.chanjet.TenantChanjetSettings.ChanjetForm;
import com.egg.chanjet.TenantChanjetSettings.ChanjetMissing;
import com.egg.chanjet.TenantChanjetSettings.ChanjetState;
import com.egg.chanjet.TenantChanjetSettings.ChanjetView;
import com.egg.common.ApiException;
import com.egg.common.Role;
import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * 好生意按公司分开（多租户方案第 7 节、MT-4 验收）：每家按自己的 tenant_chanjet 取客户端，1 号公司没填的项用环境变量，
 * 别家缺项报“好生意连接未填：缺 …”；两家都用模拟好生意时，档案、回传、失败开关、单据 ID 流水号各归各家。
 * 开放平台推来的 appTicket 按解得开的密钥与报文里的 appKey 写给对应的公司（报文由测试照 TicketProtocol 的推测格式自己加密）。
 * 环境变量换成测试值，服务器地址指向本机不通的端口（TenantDbTest），不会连到任何真实账套。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
@TestPropertySource(properties = {"egg.chanjet.app-key=" + TenantChanjetTest.ENV_APP,
        "egg.chanjet.app-secret=env-secret", "egg.chanjet.book-id=env-book", "egg.chanjet.open-token=env-open-token",
        "egg.chanjet.certificate=", "egg.chanjet.encrypt-key=" + TenantChanjetTest.ENV_KEY,
        "egg.chanjet.token-mode=static"})
class TenantChanjetTest extends TenantDbTest {

    static final String ENV_APP = "env-app";
    /** AES 密钥要 16 字节。 */
    static final String ENV_KEY = "envkey0123456789";
    static final String TODAY = LocalDate.now().toString();
    static final String TENANT_HINT = "。请软件服务商在平台上填好这家公司的好生意连接后再试；这一次没有向好生意发出任何请求";

    @Autowired
    ChanjetClients clients;
    @Autowired
    TenantChanjetSettings settings;

    /** 一家公司：管理员与磅秤员的登录、建好的单据（待审核）。 */
    record Company(long tenant, String admin, String scale, List<Long> orders) {
    }

    @AfterEach
    void defaultTenantBackToEnv() {
        jdbc.update("DELETE FROM tenant_chanjet WHERE tenant_id = 1");
    }

    Company company(String label) throws Exception {
        long tenant = newTenant(label);
        String adminPhone = newPhone();
        String scalePhone = newPhone();
        newAccount(tenant, Role.ADMIN, adminPhone, true);
        newAccount(tenant, Role.SCALE, scalePhone, true);
        return new Company(tenant, token(adminPhone, Client.WEB), token(scalePhone, Client.APP), new ArrayList<>());
    }

    void chanjetRow(long tenant, String mode, String appKey, String bookId) {
        jdbc.update("INSERT INTO tenant_chanjet (tenant_id, mode, app_key, book_id) VALUES (?, ?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE mode = VALUES(mode), app_key = VALUES(app_key), book_id = VALUES(book_id)",
                tenant, mode, appKey, bookId);
    }

    /** 同步档案、建规格、包装箱、今天的基准价与规则，再由磅秤员建 n 张待审核的单。 */
    void receiveOrders(Company c, int n) throws Exception {
        ok(post("/api/archive/sync", c.admin(), null));
        long product = idByCode(c.admin(), "products", "SP0001");
        long vendor = idByCode(c.admin(), "vendors", "GYS0001");
        long warehouse = idByCode(c.admin(), "warehouses", "CK01");
        long spec = ok(post("/api/specs", c.admin(), Map.of("name", "360枚/箱", "eggCount", 360, "stdNetJin", 90)))
                .path("id").asLong();
        long tare = ok(post("/api/tares", c.admin(), Map.of("name", "2号包装箱", "tareJin", 4, "hotkey", true)))
                .path("id").asLong();
        ok(put("/api/base-prices", c.admin(), Map.of("date", TODAY, "specId", spec, "price", 180)));
        long rule = ok(post("/api/rules", c.admin(), Map.of("name", "粉蛋收购方案", "kind", "BUY", "productId", product,
                "specId", spec, "tareBoxId", tare, "coef", 0.5))).path("id").asLong();
        for (int i = 0; i < n; i++) {
            String batchNo = ok(post("/api/batches", c.scale(), null)).path("batchNo").asText();
            c.orders().add(ok(post("/api/orders", c.scale(), Map.of("batchNo", batchNo, "vendorId", vendor, "ruleId",
                    rule, "warehouseId", warehouse, "boxes", List.of(Map.of("seq", 1, "netJin", 92))))).path("id")
                    .asLong());
        }
    }

    long idByCode(String token, String type, String code) throws Exception {
        for (JsonNode row : ok(get("/api/archive/" + type, token)).path("items")) {
            if (row.path("hsCode").asText().equals(code)) {
                return row.path("id").asLong();
            }
        }
        throw new AssertionError(type + " 里没有 " + code);
    }

    /** 审核（选项默认审核后随即回传），返回审核接口的答复。 */
    JsonNode approve(Company c, int i) throws Exception {
        return ok(post("/api/orders/" + c.orders().get(i) + "/approve", c.admin(), null));
    }

    List<JsonNode> received(long tenant) throws Exception {
        FakeChanjetClient fake = (FakeChanjetClient) TenantContext.call(tenant, clients::current);
        List<JsonNode> out = new ArrayList<>();
        for (String p : fake.sentPayloads()) {
            out.add(json.readTree(p));
        }
        return out;
    }

    // ---------------------------------------------------------------- 连接设置从哪来

    @Test
    void 一号公司没填连接设置时用环境变量() throws Exception {
        String phone = newPhone();
        newAccount(1, Role.ADMIN, phone, true);
        String admin = token(phone, Client.WEB);

        JsonNode meta = ok(get("/api/meta", admin));
        assertThat(meta.path("chanjetMode").asText()).as("没有这一行，模式跟随 CHANJET_MODE").isEqualTo("fake");
        assertThat(meta.path("bookName").asText()).as("模拟模式不读 CHANJET_BOOK_ID").isEqualTo("鑫源蛋品 2026 账套");

        chanjetRow(1, "real", null, null);
        meta = ok(get("/api/meta", admin));
        assertThat(meta.path("chanjetMode").asText()).isEqualTo("real");
        assertThat(meta.path("bookName").asText()).as("账套 ID 没填，用 CHANJET_BOOK_ID").isEqualTo("账套 env-book");
        Res sync = post("/api/archive/sync", admin, null);
        assertThat(sync.status()).isEqualTo(400);
        assertThat(sync.message()).as("appKey 等都取了环境变量，于是真的发了请求（发到本机不通的端口）")
                .contains("没有收到好生意的答复").doesNotContain("未填").doesNotContain("缺少");
    }

    @Test
    void 别家缺项时报缺什么_没填模式时跟随环境变量() throws Exception {
        Company noRow = company("没填");
        assertThat(ok(get("/api/meta", noRow.admin())).path("chanjetMode").asText()).isEqualTo("fake");
        ok(post("/api/archive/sync", noRow.admin(), null));

        Company half = company("缺项");
        chanjetRow(half.tenant(), "fake", "half-app", null);
        receiveOrders(half, 1);
        chanjetRow(half.tenant(), "real", "half-app", null);

        JsonNode meta = ok(get("/api/meta", half.admin()));
        assertThat(meta.path("chanjetMode").asText()).isEqualTo("real");
        assertThat(meta.path("bookName").asText()).as("别家不读 CHANJET_BOOK_ID").isEqualTo("未配置账套");
        String missing = "好生意连接未填：缺 appSecret、账套 ID、软证书（或 openToken）" + TENANT_HINT;
        Res sync = post("/api/archive/sync", half.admin(), null);
        assertThat(sync.status()).isEqualTo(400);
        assertThat(sync.message()).isEqualTo("同步失败，保留了上次的数据：" + missing);
        JsonNode pushed = approve(half, 0);
        assertThat(pushed.path("status").asText()).isEqualTo("APPROVED");
        assertThat(pushed.path("pushError").asText()).isEqualTo(missing);
    }

    // ---------------------------------------------------------------- 两家模拟好生意

    @Test
    void 两家模拟好生意各自同步回传_失败开关与单据ID各归各家() throws Exception {
        Company a = company("模拟A");
        Company b = company("模拟B");
        chanjetRow(a.tenant(), "fake", null, "A-2026");
        chanjetRow(b.tenant(), "fake", null, "B-2026");
        assertThat(ok(get("/api/meta", a.admin())).path("bookName").asText()).isEqualTo("账套 A-2026");
        assertThat(ok(get("/api/meta", b.admin())).path("bookName").asText()).isEqualTo("账套 B-2026");

        receiveOrders(a, 2);
        receiveOrders(b, 3);
        // B 的账套里同一个农户、商品用的是另一套编码：回传报文里出现哪套编码，就知道报文用的是谁家的档案
        jdbc.update("UPDATE vendor SET hs_code = 'GYS9001' WHERE tenant_id = ? AND hs_code = 'GYS0001'", b.tenant());
        jdbc.update("UPDATE product SET hs_code = 'SP9001' WHERE tenant_id = ? AND hs_code = 'SP0001'", b.tenant());

        assertThat(approve(a, 0).path("hsId").asText()).isEqualTo("FAKE-1");
        assertThat(approve(b, 0).path("hsId").asText()).as("B 的流水号从自己的 1 起").isEqualTo("FAKE-1");
        assertThat(approve(b, 1).path("hsId").asText()).isEqualTo("FAKE-2");

        ok(post("/api/dev/chanjet/fail-next", a.admin(), Map.of("mode", "reject")));
        assertThat(approve(b, 2).path("hsId").asText()).as("A 的失败开关不影响 B").isEqualTo("FAKE-3");
        JsonNode rejected = approve(a, 1);
        assertThat(rejected.path("status").asText()).isEqualTo("APPROVED");
        assertThat(rejected.path("pushError").asText()).isEqualTo("模拟好生意：单据被拒绝（演示用的失败开关）");

        List<JsonNode> toA = received(a.tenant());
        List<JsonNode> toB = received(b.tenant());
        assertThat(toA).hasSize(2);
        assertThat(toB).hasSize(3);
        assertThat(toA).allSatisfy(p -> {
            assertThat(p.path("custVendorCode").asText()).isEqualTo("GYS0001");
            assertThat(p.path("detailList").get(0).path("productCode").asText()).isEqualTo("SP0001");
        });
        assertThat(toB).allSatisfy(p -> {
            assertThat(p.path("custVendorCode").asText()).isEqualTo("GYS9001");
            assertThat(p.path("detailList").get(0).path("productCode").asText()).isEqualTo("SP9001");
        });
    }

    // ---------------------------------------------------------------- 平台后台读写（MT-6 用）

    @Test
    void 平台读写连接设置_密钥只说填没填_改完立即生效() throws Exception {
        Company z = company("平台");
        ChanjetView v = settings.save(z.tenant(), new ChanjetForm("real", "", "z-app", "z-book", "z-secret", null, "z-cert",
                null));
        assertThat(v).isEqualTo(new ChanjetView("real", null, "z-app", "z-book", true, false, true, false, "fake", "auto",
                ChanjetState.FILLED, List.of()));
        assertThat(jdbc.queryForObject("SELECT app_secret FROM tenant_chanjet WHERE tenant_id = ?", String.class,
                z.tenant())).isEqualTo("z-secret");
        JsonNode meta = ok(get("/api/meta", z.admin()));
        assertThat(meta.path("chanjetMode").asText()).isEqualTo("real");
        assertThat(meta.path("bookName").asText()).isEqualTo("账套 z-book");

        v = settings.save(z.tenant(), new ChanjetForm("real", null, " z-app ", "z-book", null, null, "", null));
        assertThat(v.appKey()).as("去掉首尾空白").isEqualTo("z-app");
        assertThat(v.appSecretFilled()).as("没带的密钥不改").isTrue();
        assertThat(v.certificateFilled()).as("空串清掉").isFalse();
        assertThat(v.state()).isEqualTo(ChanjetState.MISSING);
        assertThat(v.missing()).as("点了直达软证书那一格").containsExactly(new ChanjetMissing("certificate", "软证书（或 openToken）"));

        assertThatThrownBy(() -> settings.save(z.tenant(), new ChanjetForm("nope", null, null, null, null, null, null, null)))
                .isInstanceOf(ApiException.class).hasMessageContaining("nope");
        assertThatThrownBy(() -> settings.save(z.tenant(), new ChanjetForm(null, null, null, "x".repeat(51), null, null,
                null, null))).isInstanceOf(ApiException.class).hasMessageContaining("账套 ID");
        assertThat(settings.view(z.tenant()).mode()).as("报错时库里不动").isEqualTo("real");

        settings.save(1, new ChanjetForm("real", null, null, null, null, null, null, null));
        assertThat(settings.view(1).missing()).as("1 号公司没填的项算上环境变量").isEmpty();
        assertThat(settings.view(1).state()).isEqualTo(ChanjetState.FILLED);
        assertThat(settings.view(1).defaultTokenMode()).as("1 号公司跟随 CHANJET_TOKEN_MODE").isEqualTo("static");
        assertThat(settings.view(1).appKey()).as("页面上只显示库里填的").isNull();
    }

    // ---------------------------------------------------------------- 推送分发（7.2）

    static final String P_KEY = "pkey-0123456789A";
    static final String P2_KEY = "p2key-0123456789";
    static final String S_KEY = "skey-0123456789A";

    void chanjetKeys(long tenant, String appKey, String encryptKey) {
        jdbc.update("INSERT INTO tenant_chanjet (tenant_id, app_key, encrypt_key) VALUES (?, ?, ?)", tenant, appKey,
                encryptKey);
    }

    /** 像开放平台那样推一张 appTicket：明文 JSON 用消息加解密密钥做 AES 加密，再 Base64，放在 encryptMsg 里。 */
    Res pushTicket(String appKey, String ticket, String key) throws Exception {
        String plain = json.writeValueAsString(
                Map.of("msgType", "APP_TICKET", "appKey", appKey, "bizContent", Map.of("appTicket", ticket)));
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.getBytes(UTF_8), "AES"));
        return post("/api/chanjet/ticket", null,
                Map.of("encryptMsg", Base64.getEncoder().encodeToString(c.doFinal(plain.getBytes(UTF_8)))));
    }

    /** 收到了这张 appTicket 的公司。 */
    List<Long> holders(String ticket) {
        return jdbc.queryForList("SELECT tenant_id FROM chanjet_auth WHERE app_ticket = ? ORDER BY tenant_id",
                Long.class, ticket);
    }

    @Test
    void 各家各用一个应用_推送只写给解得开且appKey相同的那家() throws Exception {
        Company p = company("推送P");
        Company p2 = company("推送P2");
        chanjetKeys(p.tenant(), "p-app", P_KEY);
        chanjetKeys(p2.tenant(), "p2-app", P2_KEY);

        assertThat(ok(pushTicket("p2-app", "ticket-p2", P2_KEY)).path("result").asText()).isEqualTo("success");
        assertThat(holders("ticket-p2")).containsExactly(p2.tenant());
        ok(pushTicket("p-app", "ticket-p", P_KEY));
        assertThat(holders("ticket-p")).containsExactly(p.tenant());
        ok(pushTicket(ENV_APP, "ticket-env", ENV_KEY));
        assertThat(holders("ticket-env")).as("1 号公司没填，用环境变量里的密钥与 appKey").containsExactly(1L);

        assertThat(jdbc.queryForObject("SELECT app_key FROM chanjet_auth WHERE tenant_id = ?", String.class,
                p.tenant())).isEqualTo("p-app");
    }

    @Test
    void 多家共用一个应用_每家都写入这张appTicket_状态各看各的() throws Exception {
        Company q = company("共用Q");
        Company r = company("共用R");
        chanjetKeys(q.tenant(), "shared-app", S_KEY);
        chanjetKeys(r.tenant(), "shared-app", S_KEY);
        jdbc.update("UPDATE tenant_chanjet SET mode = 'real', token_mode = 'ticket' WHERE tenant_id = ?", q.tenant());

        ok(pushTicket("shared-app", "ticket-s", S_KEY));
        assertThat(holders("ticket-s")).containsExactly(q.tenant(), r.tenant());

        JsonNode status = ok(get("/api/chanjet/status", q.admin()));
        assertThat(status.path("tokenMode").asText()).isEqualTo("ticket");
        assertThat(status.path("ticketFresh").asBoolean()).isTrue();
        assertThat(ok(get("/api/chanjet/status", r.admin())).path("tokenMode").asText()).as("R 没设模式，跟随环境变量")
                .isEqualTo("fake");
    }

    static final String V_KEY = "vkey-0123456789A";
    static final String O_KEY = "okey-0123456789A";

    @Test
    void 拿别家的密钥加密_报文里写这家的appKey_这家的appTicket不被改写() throws Exception {
        Company victim = company("被冒充");
        Company other = company("冒充者");
        chanjetKeys(victim.tenant(), "victim-app", V_KEY);
        chanjetKeys(other.tenant(), "other-app", O_KEY);
        ok(pushTicket("victim-app", "ticket-victim", V_KEY));
        ok(pushTicket(ENV_APP, "ticket-env-real", ENV_KEY));

        assertThat(ok(pushTicket("victim-app", "ticket-forged", O_KEY)).path("result").asText()).isEqualTo("success");
        assertThat(ok(pushTicket(ENV_APP, "ticket-forged-env", O_KEY)).path("result").asText()).isEqualTo("success");

        assertThat(holders("ticket-forged")).isEmpty();
        assertThat(holders("ticket-forged-env")).as("1 号公司用环境变量的密钥，别家的密钥同样冒充不了").isEmpty();
        assertThat(holders("ticket-victim")).containsExactly(victim.tenant());
        assertThat(holders("ticket-env-real")).containsExactly(1L);
    }

    @Test
    void 谁也解不开时照旧回400_解开了但appKey对不上任何一家时不写() throws Exception {
        Res bad = pushTicket(ENV_APP, "ticket-bad", "nobodykey0123456");
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.message()).isEqualTo("消息解不开，核对 CHANJET_ENCRYPT_KEY 与开放平台的消息加解密密钥是否一致");
        assertThat(holders("ticket-bad")).isEmpty();

        assertThat(ok(pushTicket("stranger-app", "ticket-stranger", ENV_KEY)).path("result").asText())
                .isEqualTo("success");
        assertThat(holders("ticket-stranger")).isEmpty();
    }
}
