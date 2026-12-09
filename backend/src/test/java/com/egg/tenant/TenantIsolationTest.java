package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import com.egg.auth.AuthService.Client;
import com.egg.basics.Spec;
import com.egg.basics.SpecMapper;
import com.egg.chanjet.AuthStore;
import com.egg.common.Role;
import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 两家公司的数据互不可见（多租户方案第 5 节、MT-2 验收）。两家各自从模拟好生意同步档案，
 * 拿到的是同样的编码（SP0001、GYS0001……），各自建规格、包装箱、基准价、规则和单据。
 * A 公司的登录按 id 读、改、删 B 公司的东西，一律回“不存在”，B 的数据原样不动。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantIsolationTest extends TenantDbTest {

    static final String TODAY = LocalDate.now().toString();

    /** 一家公司和它的全部测试数据。orders、batchNos 按建的先后。 */
    record World(long tenant, String admin, String scale, long scaleId, long product, List<Long> vendors,
            long warehouse, long spec, long tare, long rule, List<Long> orders, List<String> batchNos) {
    }

    @Autowired
    SpecMapper specs;
    @Autowired
    AuthStore chanjetAuth;

    World a;
    World b;

    @BeforeAll
    void twoCompanies() throws Exception {
        a = world("隔离A", 1);
        b = world("隔离B", 2);
    }

    World world(String label, int orderCount) throws Exception {
        long tenant = newTenant(label);
        String adminPhone = newPhone();
        String scalePhone = newPhone();
        newAccount(tenant, Role.ADMIN, adminPhone, true);
        long scaleId = newAccount(tenant, Role.SCALE, scalePhone, true);
        String admin = token(adminPhone, Client.WEB);
        String scale = token(scalePhone, Client.APP);

        ok(post("/api/archive/sync", admin, null));
        long product = idByCode(admin, "products", "SP0001");
        List<Long> vendors = ids(ok(get("/api/archive/vendors", admin)).path("items"));
        long warehouse = idByCode(admin, "warehouses", "CK01");
        long spec = ok(post("/api/specs", admin, Map.of("name", "360枚/箱", "eggCount", 360, "stdNetJin", 90)))
                .path("id").asLong();
        long tare = ok(post("/api/tares", admin, Map.of("name", "2号包装箱", "tareJin", 4, "hotkey", true)))
                .path("id").asLong();
        ok(put("/api/base-prices", admin, Map.of("date", TODAY, "specId", spec, "price", 180)));
        long rule = ok(post("/api/rules", admin, Map.of("name", "粉蛋收购方案", "kind", "BUY", "productId", product,
                "specId", spec, "tareBoxId", tare, "coef", 0.5))).path("id").asLong();

        List<Long> orders = new ArrayList<>();
        List<String> batchNos = new ArrayList<>();
        for (int i = 0; i < orderCount; i++) {
            String batchNo = ok(post("/api/batches", scale, null)).path("batchNo").asText();
            orders.add(ok(post("/api/orders", scale, order(batchNo, vendors.get(0), rule, warehouse))).path("id").asLong());
            batchNos.add(batchNo);
        }
        return new World(tenant, admin, scale, scaleId, product, vendors, warehouse, spec, tare, rule, orders, batchNos);
    }

    static Map<String, Object> order(String batchNo, long vendor, long rule, long warehouse) {
        return Map.of("batchNo", batchNo, "vendorId", vendor, "ruleId", rule, "warehouseId", warehouse,
                "boxes", List.of(Map.of("seq", 1, "netJin", 92), Map.of("seq", 2, "netJin", 91)));
    }

    long idByCode(String token, String type, String code) throws Exception {
        for (JsonNode row : ok(get("/api/archive/" + type, token)).path("items")) {
            if (row.path("hsCode").asText().equals(code)) {
                return row.path("id").asLong();
            }
        }
        throw new AssertionError(type + " 里没有 " + code);
    }

    static List<Long> ids(JsonNode array) {
        List<Long> out = new ArrayList<>();
        array.forEach(n -> out.add(n.path("id").asLong()));
        return out;
    }

    // ---------------------------------------------------------------- 相同编码，各看各的

    @Test
    void 两家用相同的好生意编码各有一份档案_互相看不到() throws Exception {
        assertThat(a.product()).isNotEqualTo(b.product());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE hs_code = 'SP0001' AND tenant_id IN (?, ?)",
                Integer.class, a.tenant(), b.tenant())).isEqualTo(2);

        JsonNode products = ok(get("/api/archive/products", a.admin())).path("items");
        assertThat(ids(products)).doesNotContain(b.product()).hasSize(2);
        assertThat(ids(ok(get("/api/archive/vendors", a.admin())).path("items")))
                .hasSize(4).doesNotContainAnyElementsOf(b.vendors());
        // 两家的农户手机号也一样，按尾号找只找到自己家的
        assertThat(ids(ok(get("/api/farmers?tail=1234", a.scale()))))
                .isNotEmpty().isSubsetOf(a.vendors());
    }

    @Test
    void 批次号与单号每家各自从1起() {
        assertThat(a.batchNos().get(0)).isEqualTo(b.batchNos().get(0)).endsWith("-1");
        assertThat(code(a.orders().get(0))).isEqualTo(code(b.orders().get(0)));
    }

    String code(long order) {
        return jdbc.queryForObject("SELECT code FROM purchase_order WHERE id = ?", String.class, order);
    }

    /**
     * 批次号每家各自从 1 起，别家发的批次号会与本家已有的单同号（审查时：A 的磅秤员提交了带 B 批次号的草稿，
     * 回的是 A 的那张单，APP 当成已提交删了草稿）。同号但内容不同的提交要报错，APP 遇到错误保留草稿。
     */
    @Test
    void 带别家批次号的草稿与本家已有单同号_提交报错_本家的单不动() throws Exception {
        String sameNo = b.batchNos().get(0);
        assertThat(sameNo).isEqualTo(a.batchNos().get(0));

        Res r = post("/api/orders", a.scale(), order(sameNo, b.vendors().get(0), b.rule(), b.warehouse()));

        assertThat(r.code()).as(r.body().toString()).isEqualTo("INVALID");
        assertThat(r.message()).contains(sameNo);
        assertUnchanged(a, 0);
    }

    @Test
    void 同一批次号再次提交但农户或逐箱净重不同_报错_原来的单不动() throws Exception {
        String no = a.batchNos().get(0);
        Map<String, Object> otherVendor = order(no, a.vendors().get(1), a.rule(), a.warehouse());
        Map<String, Object> otherBoxes = Map.of("batchNo", no, "vendorId", a.vendors().get(0), "ruleId", a.rule(),
                "warehouseId", a.warehouse(), "boxes", List.of(Map.of("seq", 1, "netJin", 92), Map.of("seq", 2, "netJin", 90)));

        for (Map<String, Object> body : List.of(otherVendor, otherBoxes)) {
            assertThat(post("/api/orders", a.scale(), body).code()).as(body.toString()).isEqualTo("INVALID");
        }
        assertUnchanged(a, 0);
    }

    @Test
    void 同一次提交重发_返回原来那张单() throws Exception {
        JsonNode again = ok(post("/api/orders", a.scale(),
                order(a.batchNos().get(0), a.vendors().get(0), a.rule(), a.warehouse())));

        assertThat(again.path("id").asLong()).isEqualTo(a.orders().get(0));
        assertUnchanged(a, 0);
    }

    /** 这家的单还是原来那几张，第 i 张的农户与逐箱净重没变。 */
    void assertUnchanged(World w, int i) throws Exception {
        assertThat(ids(ok(get("/api/orders?tab=all", w.admin())).path("items"))).containsExactlyElementsOf(w.orders());
        long id = w.orders().get(i);
        assertThat(ok(get("/api/orders/" + id, w.admin())).path("vendor").path("id").asLong()).isEqualTo(w.vendors().get(0));
        List<Double> nets = new ArrayList<>();
        ok(get("/api/orders/" + id + "/records", w.admin())).path("boxes").forEach(box -> nets.add(box.path("netJin").asDouble()));
        assertThat(nets).containsExactly(92.0, 91.0);
    }

    @Test
    void 列表只有自己家的() throws Exception {
        assertThat(ids(ok(get("/api/orders?tab=all", a.admin())).path("items"))).containsExactlyElementsOf(a.orders());
        assertThat(ids(ok(get("/api/specs", a.admin())))).containsExactly(a.spec());
        assertThat(ids(ok(get("/api/tares", a.admin())))).containsExactly(a.tare());
        assertThat(ids(ok(get("/api/rules", a.admin())))).containsExactly(a.rule());
        assertThat(ids(ok(get("/api/accounts", a.admin())))).containsExactly(a.scaleId());
        JsonNode boot = ok(get("/api/app/bootstrap", a.scale()));
        assertThat(ids(boot.path("rules"))).containsExactly(a.rule());
        assertThat(ids(boot.path("specs"))).containsExactly(a.spec());
        assertThat(ok(get("/api/orders/counts", a.admin())).path("pending").asLong()).isEqualTo(1);
    }

    /** 这几条是带子查询或联表的自定义 SQL：按手机号搜单据、搜农户，磅秤员最近收过的农户。 */
    @Test
    void 带子查询和联表的查询也只有自己家的() throws Exception {
        assertThat(ids(ok(get("/api/orders?tab=all&q=1234", a.admin())).path("items"))).containsExactlyElementsOf(a.orders());
        assertThat(ids(ok(get("/api/archive/vendors?q=1234", a.admin())).path("items")))
                .isNotEmpty().isSubsetOf(a.vendors());
        assertThat(ids(ok(get("/api/farmers/recent", a.scale())))).containsExactly(a.vendors().get(0));
    }

    @Test
    void 设置每家各自一份() throws Exception {
        ok(put("/api/settings", a.admin(), Map.of("values", Map.of("round.mode", "floor"))));

        assertThat(setting(a.admin(), "round.mode")).isEqualTo("floor");
        assertThat(setting(b.admin(), "round.mode")).isEqualTo("half");
    }

    String setting(String token, String key) throws Exception {
        for (JsonNode item : ok(get("/api/settings", token)).path("items")) {
            if (item.path("key").asText().equals(key)) {
                return item.path("value").asText();
            }
        }
        throw new AssertionError("没有设置项 " + key);
    }

    // ---------------------------------------------------------------- 按 id 读、改、删别家的

    @Test
    void 按id读别家的单据与箱码都是不存在() throws Exception {
        long theirs = b.orders().get(0);
        assertNotFound("单据详情", get("/api/orders/" + theirs, a.admin()));
        assertNotFound("逐箱流水", get("/api/orders/" + theirs + "/records", a.admin()));
        // A 没有第二个批次，B 有
        assertNotFound("箱码", get("/api/boxes/lookup?code=" + b.batchNos().get(1) + "%231", a.admin()));
        assertNotFound("计价预览", post("/api/orders/quote", a.scale(), Map.of("ruleId", b.rule(), "boxNetJin", List.of(92))));
    }

    @Test
    void 改别家的单据_规则_规格_包装箱_基准价_账号都不生效() throws Exception {
        long theirs = b.orders().get(0);
        Map<String, Callable<Res>> attempts = new LinkedHashMap<>();
        attempts.put("整单修改", () -> put("/api/orders/" + theirs, a.admin(), Map.of("bizDate", TODAY,
                "vendorId", a.vendors().get(0), "ruleId", a.rule(), "warehouseId", a.warehouse(),
                "boxes", List.of(Map.of("seq", 1, "netJin", 50)))));
        for (String action : List.of("approve", "push", "unapprove", "mark-pushed", "void")) {
            attempts.put(action, () -> post("/api/orders/" + theirs + "/" + action, a.admin(), Map.of()));
        }
        attempts.put("改规格", () -> put("/api/specs/" + b.spec(), a.admin(), Map.of("name", "偷改", "enabled", false)));
        attempts.put("改包装箱", () -> put("/api/tares/" + b.tare(), a.admin(), Map.of("name", "偷改", "enabled", false)));
        attempts.put("改规则", () -> put("/api/rules/" + b.rule(), a.admin(), Map.of("coef", 9)));
        attempts.put("改规则行情价", () -> put("/api/rules/" + b.rule() + "/price", a.admin(), Map.of("price", 999)));
        attempts.put("录别家规格的基准价", () -> put("/api/base-prices", a.admin(),
                Map.of("date", TODAY, "specId", b.spec(), "price", 1)));
        attempts.put("重置别家磅秤员密码", () -> post("/api/accounts/" + b.scaleId() + "/reset-password", a.admin(), Map.of()));
        attempts.put("停用别家磅秤员", () -> put("/api/accounts/" + b.scaleId() + "/enabled", a.admin(),
                Map.of("enabled", false)));
        attempts.put("用别家农户建单", () -> post("/api/orders", a.scale(),
                order(newBatch(a.scale()), b.vendors().get(0), a.rule(), a.warehouse())));
        attempts.put("用别家规则建单", () -> post("/api/orders", a.scale(),
                order(newBatch(a.scale()), a.vendors().get(0), b.rule(), a.warehouse())));
        attempts.put("用别家仓库建单", () -> post("/api/orders", a.scale(),
                order(newBatch(a.scale()), a.vendors().get(0), a.rule(), b.warehouse())));
        for (Map.Entry<String, Callable<Res>> e : attempts.entrySet()) {
            assertNotFound(e.getKey(), e.getValue().call());
        }

        // B 的东西原样不动
        JsonNode order = ok(get("/api/orders/" + theirs, b.admin()));
        assertThat(order.path("status").asText()).isEqualTo("PENDING");
        assertThat(ok(get("/api/orders/" + theirs + "/records", b.admin())).path("boxes").size()).isEqualTo(2);
        assertThat(ok(get("/api/specs", b.admin())).get(0).path("name").asText()).isEqualTo("360枚/箱");
        assertThat(ok(get("/api/tares", b.admin())).get(0).path("enabled").asBoolean()).isTrue();
        JsonNode rule = ok(get("/api/rules", b.admin())).get(0);
        assertThat(rule.path("coef").decimalValue()).isEqualByComparingTo("0.5");
        assertThat(rule.path("ownPrice").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM rule_price WHERE rule_id = ?", Integer.class, b.rule()))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT base_price FROM base_price WHERE spec_id = ? AND price_date = ?",
                java.math.BigDecimal.class, b.spec(), TODAY)).isEqualByComparingTo("180");
        assertThat(get("/api/app/bootstrap", b.scale()).status()).as("B 的磅秤员没被停用、没被重置").isEqualTo(200);
    }

    String newBatch(String token) throws Exception {
        return ok(post("/api/batches", token, null)).path("batchNo").asText();
    }

    /** 回 404，或者回现有的“××不存在”（INVALID）。 */
    static void assertNotFound(String what, Res r) {
        if (!r.code().equals("NOT_FOUND")) {
            assertThat(r.code()).as(what + "：" + r.body()).isEqualTo("INVALID");
            assertThat(r.message()).as(what).endsWith("不存在");
        }
    }

    // ---------------------------------------------------------------- 插件本身

    @Test
    void 经接口写进库的行都记在登录人的公司名下() {
        long t = a.tenant();
        assertThat(tenantOf("spec", a.spec())).isEqualTo(t);
        assertThat(tenantOf("tare_box", a.tare())).isEqualTo(t);
        assertThat(tenantOf("pricing_rule", a.rule())).isEqualTo(t);
        assertThat(tenantOf("purchase_order", a.orders().get(0))).isEqualTo(t);
        assertThat(jdbc.queryForList("SELECT DISTINCT tenant_id FROM weigh_record WHERE order_id = ?", Long.class,
                a.orders().get(0))).containsExactly(t);
        assertThat(jdbc.queryForList("SELECT DISTINCT tenant_id FROM vendor_phone WHERE vendor_id = ?", Long.class,
                a.vendors().get(0))).containsExactly(t);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM batch_seq WHERE tenant_id = ?", Integer.class, t)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM base_price WHERE tenant_id = ?", Integer.class, t)).isEqualTo(1);
    }

    long tenantOf(String table, long id) {
        return jdbc.queryForObject("SELECT tenant_id FROM " + table + " WHERE id = ?", Long.class, id);
    }

    @Test
    void 不设公司时查询直接抛异常_指定公司后只查到这家的() {
        assertThatThrownBy(() -> specs.selectList(null)).hasRootCauseInstanceOf(TenantContext.Missing.class);
        assertThatThrownBy(() -> chanjetAuth.load("any-app")).isInstanceOf(TenantContext.Missing.class);

        List<Spec> mine = TenantContext.call(a.tenant(), () -> specs.selectList(null));
        assertThat(mine).extracting(s -> s.id).containsExactly(a.spec());
    }

    /** 手机号全局唯一（多租户方案 8.3）：B 用 A 的磅秤员手机号开账号被拒，提示里不出现 A 是哪家。 */
    @Test
    void 别家已用的手机号开不了账号_提示不说是哪家() throws Exception {
        String taken = jdbc.queryForObject("SELECT phone FROM account WHERE id = ?", String.class, a.scaleId());
        String aName = jdbc.queryForObject("SELECT name FROM tenant WHERE id = ?", String.class, a.tenant());
        Res r = post("/api/accounts", b.admin(), Map.of("name", "重名", "phone", taken));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(400);
        assertThat(r.code()).isEqualTo("INVALID");
        assertThat(r.message()).contains("手机号").doesNotContain(aName);
        assertThat(jdbc.queryForList("SELECT tenant_id FROM account WHERE phone = ?", Long.class, taken))
                .containsExactly(a.tenant());
    }

    @Test
    void 当前登录人的响应里没有公司id() throws Exception {
        JsonNode me = ok(get("/api/auth/me", a.admin()));
        assertThat(me.has("tenantId")).isFalse();
        assertThat(me.path("role").asText()).isEqualTo("ADMIN");
    }
}
