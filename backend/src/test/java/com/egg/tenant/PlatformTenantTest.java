package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import com.egg.auth.AuthService.Client;
import com.egg.common.Role;
import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 平台后台（多租户方案 9.1、MT-5 验收）：平台管理员开通公司、给公司开管理员、重置密码、停用公司与管理员，
 * 公司管理员在租户 Web 上看到的效果。两种 token 互相调不了对方的接口。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class PlatformTenantTest extends TenantDbTest {

    static final String TENANTS = "/api/platform/tenants";
    static final String TENANT_DISABLED = "公司账号已停用，请联系软件服务商";

    String platform;
    String platformPhone;

    @BeforeAll
    void platformAdmin() throws Exception {
        platformPhone = "198" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
        jdbc.update("INSERT INTO platform_admin (name, phone, password_hash) VALUES (?, ?, ?)",
                "测试平台管理员", platformPhone, BCRYPT.encode(PASSWORD));
        platform = platformLogin(platformPhone, PASSWORD);
    }

    String platformLogin(String phone, String password) throws Exception {
        return ok(post("/api/platform/auth/login", null, Map.of("phone", phone, "password", password))).path("token").asText();
    }

    static String uniqueName(String label) {
        return label + ThreadLocalRandom.current().nextInt(1_000_000);
    }

    static Map<String, Object> admin(String name, String phone, String password) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("name", name);
        a.put("phone", phone);
        if (password != null) {
            a.put("password", password);
        }
        return a;
    }

    Res createTenant(String name, String adminPhone, String password) throws Exception {
        return post(TENANTS, platform, Map.of("name", name, "admin", admin("首个管理员", adminPhone, password)));
    }

    JsonNode row(long tenantId) throws Exception {
        for (JsonNode r : ok(get(TENANTS, platform))) {
            if (r.path("id").asLong() == tenantId) {
                return r;
            }
        }
        throw new AssertionError("平台列表里没有公司 " + tenantId);
    }

    @Test
    void 新建公司后首个管理员能登录Web_只看到新公司的空数据() throws Exception {
        // 别家已有磅秤员和规格，新公司的管理员不应看到
        long other = newTenant("对照");
        newAccount(other, Role.SCALE, newPhone(), true);
        jdbc.update("INSERT INTO spec (tenant_id, name, egg_count, std_net_jin, enabled) VALUES (?, '对照规格', 240, 30, 1)", other);
        String phone = newPhone();

        JsonNode created = ok(createTenant(uniqueName("新建"), phone, "Egg 2026!"));

        assertThat(created.path("password").asText()).isEqualTo("Egg 2026!");
        long id = created.path("tenant").path("id").asLong();
        assertThat(jdbc.queryForMap("SELECT tenant_id, role, enabled FROM account WHERE phone = ?", phone))
                .containsEntry("tenant_id", id).containsEntry("role", "ADMIN").containsEntry("enabled", true);

        String admin = ok(login(phone, "Egg 2026!", Client.WEB)).path("token").asText();
        assertThat(ok(get("/api/orders", admin)).path("total").asLong()).isZero();
        assertThat(ok(get("/api/accounts", admin))).isEmpty();
        assertThat(ok(get("/api/specs", admin))).isEmpty();

        JsonNode row = row(id);
        assertThat(row.path("enabled").asBoolean()).isTrue();
        assertThat(row.path("adminCount").asInt()).isEqualTo(1);
        assertThat(row.path("scaleCount").asInt()).isZero();
        assertThat(row.path("lastLoginAt").isNull()).as("登录过一次").isFalse();
        assertThat(row.path("chanjet").asText()).as("部署是模拟模式，没单独设的公司跟随").isEqualTo("FAKE");

        JsonNode admins = ok(get(TENANTS + "/" + id + "/admins", platform));
        assertThat(admins).hasSize(1);
        assertThat(admins.get(0).path("phone").asText()).isEqualTo(phone);
        assertThat(admins.get(0).has("password")).as("密码只在新建那一次出现").isFalse();
    }

    @Test
    void 不带密码时生成6位数字_用它能登录() throws Exception {
        String phone = newPhone();
        String password = ok(createTenant(uniqueName("生成"), phone, null)).path("password").asText();

        assertThat(password).matches("\\d{6}");
        assertThat(login(phone, password, Client.WEB).status()).isEqualTo(200);
    }

    /** 平台列表只给这几项，不带任何业务数据和好生意密钥。 */
    @Test
    void 公司列表只有概况字段() throws Exception {
        long id = ok(createTenant(uniqueName("字段"), newPhone(), null)).path("tenant").path("id").asLong();

        Set<String> fields = new TreeSet<>();
        row(id).fieldNames().forEachRemaining(fields::add);

        assertThat(fields).containsExactlyInAnyOrder("id", "name", "enabled", "adminCount", "scaleCount", "lastLoginAt",
                "chanjet");
    }

    @Test
    void 重置管理员密码后旧登录失效_新密码能登录() throws Exception {
        String phone = newPhone();
        JsonNode created = ok(createTenant(uniqueName("重置"), phone, "first-pass-1"));
        long id = created.path("tenant").path("id").asLong();
        long adminId = created.path("account").path("id").asLong();
        String old = token(phone, "first-pass-1");

        String generated = ok(post(TENANTS + "/" + id + "/admins/" + adminId + "/reset-password", platform, null))
                .path("password").asText();

        assertThat(generated).matches("\\d{6}");
        assertThat(get("/api/orders", old).status()).isEqualTo(401);
        assertThat(login(phone, "first-pass-1", Client.WEB).message()).isEqualTo("手机号或密码不对");
        String fresh = token(phone, generated);
        assertThat(fresh).isNotEqualTo(old);
        assertThat(get("/api/orders", fresh).status()).isEqualTo(200);

        ok(post(TENANTS + "/" + id + "/admins/" + adminId + "/reset-password", platform, Map.of("password", "Second 2")));

        assertThat(get("/api/orders", fresh).status()).isEqualTo(401);
        assertThat(login(phone, "Second 2", Client.WEB).status()).isEqualTo(200);
    }

    @Test
    void 停用公司后管理员401带原话_恢复后旧登录照常() throws Exception {
        String phone = newPhone();
        long id = ok(createTenant(uniqueName("停用"), phone, "pass-123456")).path("tenant").path("id").asLong();
        String admin = token(phone, "pass-123456");

        JsonNode off = ok(put(TENANTS + "/" + id + "/enabled", platform, Map.of("enabled", false)));

        assertThat(off.path("enabled").asBoolean()).isFalse();
        assertThat(row(id).path("enabled").asBoolean()).isFalse();
        Res r = get("/api/orders", admin);
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.code()).isEqualTo("UNAUTHENTICATED");
        assertThat(r.message()).isEqualTo(TENANT_DISABLED);
        assertThat(login(phone, "pass-123456", Client.WEB).message()).isEqualTo(TENANT_DISABLED);

        ok(put(TENANTS + "/" + id + "/enabled", platform, Map.of("enabled", true)));

        assertThat(get("/api/orders", admin).status()).isEqualTo(200);
    }

    @Test
    void 停用一个管理员不影响同公司的另一个() throws Exception {
        String phone1 = newPhone();
        String phone2 = newPhone();
        JsonNode created = ok(createTenant(uniqueName("两位"), phone1, "pass-111111"));
        long id = created.path("tenant").path("id").asLong();
        long admin1 = created.path("account").path("id").asLong();
        JsonNode second = ok(post(TENANTS + "/" + id + "/admins", platform, admin("第二位", phone2, "pass-222222")));
        assertThat(second.path("password").asText()).isEqualTo("pass-222222");
        String t1 = token(phone1, "pass-111111");
        String t2 = token(phone2, "pass-222222");

        JsonNode off = ok(put(TENANTS + "/" + id + "/admins/" + admin1 + "/enabled", platform, Map.of("enabled", false)));

        assertThat(off.path("enabled").asBoolean()).isFalse();
        assertThat(get("/api/orders", t1).status()).isEqualTo(401);
        assertThat(get("/api/orders", t2).status()).isEqualTo(200);
        assertThat(login(phone1, "pass-111111", Client.WEB).message()).as("管理员是平台停用的").isEqualTo("账号已停用，请联系软件服务商");
        assertThat(row(id).path("adminCount").asInt()).as("只数启用的").isEqualTo(1);

        ok(put(TENANTS + "/" + id + "/admins/" + admin1 + "/enabled", platform, Map.of("enabled", true)));

        assertThat(login(phone1, "pass-111111", Client.WEB).status()).isEqualTo(200);
    }

    @Test
    void 两种登录互相调不了对方的接口() throws Exception {
        String phone = newPhone();
        ok(createTenant(uniqueName("互拒"), phone, "pass-123456"));
        String admin = token(phone, "pass-123456");

        for (Res r : new Res[] {get(TENANTS, admin), get("/api/platform/auth/me", admin), get(TENANTS, null)}) {
            assertThat(r.status()).isEqualTo(401);
        }
        for (Res r : new Res[] {get("/api/orders", platform), get("/api/auth/me", platform)}) {
            assertThat(r.status()).isEqualTo(401);
        }
        assertThat(ok(get("/api/platform/auth/me", platform)).path("phone").asText()).isEqualTo(platformPhone);
    }

    @Test
    void 手机号被别家占用时提示不说是哪家_公司也不留下() throws Exception {
        String taken = newPhone();
        newAccount(newTenant("占用"), Role.SCALE, taken, true);
        String name = uniqueName("占号");

        Res r = createTenant(name, taken, null);

        assertThat(r.status()).isEqualTo(400);
        assertThat(r.message()).isEqualTo("这个手机号已有账号");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE name = ?", Integer.class, name)).isZero();

        long id = ok(createTenant(name, newPhone(), null)).path("tenant").path("id").asLong();
        assertThat(post(TENANTS + "/" + id + "/admins", platform, admin("再加一位", taken, null)).message())
                .isEqualTo("这个手机号已有账号");
    }

    /**
     * 同名的几个请求同时到，抢到名称的那个又因手机号被占用整个撤回时，排在后面的几个会在名称索引上互相等待，
     * InnoDB 判死锁回 500（9535373 上每 64 个请求约有 2 个）。每轮 6 个请求同时新建同一个名称，一半用已被占用的手机号。
     */
    @Test
    void 同时新建同名或同手机号的公司_都回原话不回500() throws Exception {
        String taken = newPhone();
        newAccount(newTenant("占号"), Role.SCALE, taken, true);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            for (int round = 0; round < 10; round++) {
                String name = uniqueName("并发");
                CyclicBarrier together = new CyclicBarrier(6);
                List<Future<Res>> runs = new ArrayList<>();
                for (int i = 0; i < 6; i++) {
                    String phone = i % 2 == 0 ? taken : newPhone();
                    runs.add(pool.submit(() -> {
                        together.await(30, TimeUnit.SECONDS);
                        return createTenant(name, phone, null);
                    }));
                }
                List<Res> all = new ArrayList<>();
                for (Future<Res> run : runs) {
                    all.add(run.get());
                }
                assertThat(all).filteredOn(r -> r.status() == 200).as("%s", all).hasSize(1);
                assertThat(all).filteredOn(r -> r.status() != 200).allSatisfy(r -> {
                    assertThat(r.status()).as("%s", r.body()).isEqualTo(400);
                    assertThat(r.message()).isIn("已有同名的公司", "这个手机号已有账号");
                });
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account a JOIN tenant t ON t.id = a.tenant_id"
                        + " WHERE t.name = ?", Integer.class, name)).as("建成的那家有且只有一个管理员").isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 公司名称不能重复_改名也一样() throws Exception {
        String name = uniqueName("同名");
        ok(createTenant(name, newPhone(), null));
        long other = ok(createTenant(uniqueName("另一家"), newPhone(), null)).path("tenant").path("id").asLong();

        assertThat(createTenant(name, newPhone(), null).message()).isEqualTo("已有同名的公司");
        assertThat(put(TENANTS + "/" + other, platform, Map.of("name", name)).message()).isEqualTo("已有同名的公司");

        String renamed = uniqueName("改名");
        assertThat(ok(put(TENANTS + "/" + other, platform, Map.of("name", renamed))).path("name").asText()).isEqualTo(renamed);
    }

    /** 全角空格（U+3000）也是空白：只有它时与空着一样回原话，首尾的去掉再存。 */
    @Test
    void 公司名称与姓名只有全角空格时回原话_首尾的全角空格去掉() throws Exception {
        String blank = "\u3000\u3000";
        assertThat(post(TENANTS, platform, Map.of("name", blank, "admin", admin("甲", newPhone(), null))).message())
                .isEqualTo("填写公司名称");
        assertThat(createTenantWithAdmin(uniqueName("全角"), blank).message()).isEqualTo("填写姓名");

        String name = uniqueName("全角");
        String phone = newPhone();
        JsonNode created = ok(post(TENANTS, platform, Map.of("name", "\u3000" + name + "\u3000",
                "admin", admin("\u3000李经理\u3000", phone, "pass-123456"))));
        long id = created.path("tenant").path("id").asLong();
        assertThat(created.path("tenant").path("name").asText()).isEqualTo(name);
        assertThat(created.path("account").path("name").asText()).isEqualTo("李经理");

        assertThat(put(TENANTS + "/" + id, platform, Map.of("name", blank)).message()).isEqualTo("填写公司名称");
        assertThat(ok(put(TENANTS + "/" + id, platform, Map.of("name", name + "\u3000"))).path("name").asText())
                .isEqualTo(name);
        assertThat(post(TENANTS + "/" + id + "/admins", platform, admin(blank, newPhone(), null)).message())
                .isEqualTo("填写姓名");

        String admin = token(phone, "pass-123456");
        assertThat(post("/api/accounts", admin, Map.of("name", blank, "phone", newPhone())).message())
                .as("租户端新增磅秤员同一口径").isEqualTo("填写姓名");
        assertThat(ok(post("/api/accounts", admin, Map.of("name", "\u3000张师傅", "phone", newPhone())))
                .path("account").path("name").asText()).isEqualTo("张师傅");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account WHERE tenant_id = ? AND TRIM(name) = ''",
                Integer.class, id)).isZero();
    }

    Res createTenantWithAdmin(String name, String adminName) throws Exception {
        return post(TENANTS, platform, Map.of("name", name, "admin", admin(adminName, newPhone(), null)));
    }

    @Test
    void 别家的管理员和磅秤员在这家名下都不存在() throws Exception {
        String phoneA = newPhone();
        String phoneB = newPhone();
        long a = ok(createTenant(uniqueName("甲"), phoneA, "pass-aaaaaa")).path("tenant").path("id").asLong();
        long adminB = ok(createTenant(uniqueName("乙"), phoneB, "pass-bbbbbb")).path("account").path("id").asLong();
        long scaleA = newAccount(a, Role.SCALE, newPhone(), true);
        String b = token(phoneB, "pass-bbbbbb");

        for (long wrong : new long[] {adminB, scaleA}) {
            Res reset = post(TENANTS + "/" + a + "/admins/" + wrong + "/reset-password", platform, null);
            Res off = put(TENANTS + "/" + a + "/admins/" + wrong + "/enabled", platform, Map.of("enabled", false));
            for (Res r : new Res[] {reset, off}) {
                assertThat(r.status()).isEqualTo(404);
                assertThat(r.message()).isEqualTo("账号不存在");
            }
        }
        assertThat(get("/api/orders", b).status()).as("乙的管理员没被动到").isEqualTo(200);
        assertThat(ok(get(TENANTS + "/" + a + "/admins", platform))).hasSize(1);

        long missing = a + 1_000_000;
        assertThat(get(TENANTS + "/" + missing + "/admins", platform).status()).isEqualTo(404);
        assertThat(post(TENANTS + "/" + missing + "/admins", platform, admin("无主", newPhone(), null)).message())
                .isEqualTo("公司不存在");
    }

    String chanjet(long tenantId) {
        return TENANTS + "/" + tenantId + "/chanjet";
    }

    /** 好生意连接表单：键值成对，没列出的项不带。 */
    static Map<String, Object> form(String... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    static List<String> missing(JsonNode view, String part) {
        List<String> out = new ArrayList<>();
        view.path("missing").forEach(m -> out.add(m.path(part).asText()));
        return out;
    }

    @Test
    void 好生意连接_列表与详情同一口径() throws Exception {
        long id = ok(createTenant(uniqueName("好生意"), newPhone(), null)).path("tenant").path("id").asLong();

        JsonNode v = ok(get(chanjet(id), platform));
        assertThat(v.path("mode").isNull()).as("没单独设").isTrue();
        assertThat(v.path("defaultMode").asText()).isEqualTo("fake");
        assertThat(v.path("state").asText()).as("部署是模拟模式，没单独设的公司跟随").isEqualTo("FAKE");
        assertThat(row(id).path("chanjet").asText()).isEqualTo("FAKE");

        v = ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k")));
        assertThat(v.path("state").asText()).isEqualTo("MISSING");
        assertThat(missing(v, "field")).as("点了直达的那一格").containsExactly("appSecret", "bookId", "certificate");
        assertThat(missing(v, "label")).containsExactly("appSecret", "账套 ID", "软证书（或 openToken）");
        assertThat(row(id).path("chanjet").asText()).isEqualTo("MISSING");

        v = ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k", "bookId", "b", "appSecret", "s",
                "certificate", "c")));
        assertThat(v.path("state").asText()).isEqualTo("FILLED");
        assertThat(v.path("missing")).isEmpty();
        assertThat(row(id).path("chanjet").asText()).isEqualTo("FILLED");

        v = ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k", "bookId", "  ", "tokenMode", "ticket")));
        assertThat(missing(v, "label")).as("只有空格不算填了；ticket 方式还要消息加解密密钥")
                .containsExactly("账套 ID", "消息加解密密钥");
        assertThat(row(id).path("chanjet").asText()).isEqualTo("MISSING");

        v = ok(put(chanjet(id), platform, form("mode", "fake", "appKey", "k", "bookId", "b")));
        assertThat(v.path("state").asText()).isEqualTo("FAKE");
        assertThat(v.path("missing")).as("模拟模式什么都不缺").isEmpty();
        assertThat(v.path("appSecretFilled").asBoolean()).as("切到模拟不丢真实账套的密钥").isTrue();
        assertThat(row(id).path("chanjet").asText()).isEqualTo("FAKE");
    }

    @Test
    void 读取不回密钥原值_没带的不改_空串清掉() throws Exception {
        long id = ok(createTenant(uniqueName("密钥"), newPhone(), null)).path("tenant").path("id").asLong();
        String[] secrets = {"secret-raw-1", "open-raw-1", "cert-raw-1", "enc-raw-1"};

        JsonNode saved = ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k-1", "bookId", "b-1",
                "appSecret", secrets[0], "openToken", secrets[1], "certificate", secrets[2], "encryptKey", secrets[3])));

        for (JsonNode body : List.of(saved, ok(get(chanjet(id), platform)))) {
            assertThat(body.toString()).doesNotContain(secrets);
            for (String f : new String[] {"appSecretFilled", "openTokenFilled", "certificateFilled", "encryptKeyFilled"}) {
                assertThat(body.path(f).asBoolean()).as(f).isTrue();
            }
        }

        ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k-2", "bookId", "b-1")));
        assertThat(jdbc.queryForMap("SELECT app_key, app_secret, open_token, certificate, encrypt_key FROM tenant_chanjet"
                + " WHERE tenant_id = ?", id)).as("没带的密钥不改，带了的普通项照改").containsValues("k-2", secrets[0],
                        secrets[1], secrets[2], secrets[3]);

        JsonNode cleared = ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k-2", "bookId", "b-1",
                "appSecret", "", "openToken", "")));
        assertThat(cleared.path("appSecretFilled").asBoolean()).isFalse();
        assertThat(cleared.path("openTokenFilled").asBoolean()).isFalse();
        assertThat(cleared.path("certificateFilled").asBoolean()).isTrue();
        assertThat(missing(cleared, "field")).containsExactly("appSecret");
        assertThat(jdbc.queryForMap("SELECT app_secret, open_token FROM tenant_chanjet WHERE tenant_id = ?", id))
                .as("空串清掉").containsEntry("app_secret", null).containsEntry("open_token", null);
    }

    @Test
    void 公司不存在时读写好生意连接回404_不留下设置() throws Exception {
        long missing = ok(createTenant(uniqueName("无此"), newPhone(), null)).path("tenant").path("id").asLong() + 1_000_000;

        for (Res r : new Res[] {get(chanjet(missing), platform), put(chanjet(missing), platform, form("mode", "fake"))}) {
            assertThat(r.status()).isEqualTo(404);
            assertThat(r.message()).isEqualTo("公司不存在");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_chanjet WHERE tenant_id = ?", Integer.class, missing))
                .isZero();
    }

    @Test
    void 不认识的模式回400_库里不动() throws Exception {
        long id = ok(createTenant(uniqueName("错模式"), newPhone(), null)).path("tenant").path("id").asLong();
        ok(put(chanjet(id), platform, form("mode", "real", "appKey", "k")));

        Res r = put(chanjet(id), platform, form("mode", "nope", "appKey", "changed"));

        assertThat(r.status()).isEqualTo(400);
        assertThat(r.message()).contains("nope");
        assertThat(ok(get(chanjet(id), platform)).path("appKey").asText()).isEqualTo("k");

        Res token = put(chanjet(id), platform, form("mode", "real", "tokenMode", "xx", "appKey", "changed"));

        assertThat(token.status()).isEqualTo(400);
        assertThat(token.message()).as("用表单上的叫法，不提环境变量名")
                .isEqualTo("openToken 取法 xx 不认识，只能是 auto、ticket、certificate 或 static");
        assertThat(ok(get(chanjet(id), platform)).path("appKey").asText()).isEqualTo("k");
    }

    @Test
    void 直接改库换了平台管理员的密码_旧登录失效() throws Exception {
        String phone = "198" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
        jdbc.update("INSERT INTO platform_admin (name, phone, password_hash) VALUES (?, ?, ?)", "换密码", phone,
                BCRYPT.encode(PASSWORD));
        String old = platformLogin(phone, PASSWORD);
        assertThat(platformLogin(phone, PASSWORD)).as("没改库时重复登录拿到同一个").isEqualTo(old);

        jdbc.update("UPDATE platform_admin SET password_hash = ? WHERE phone = ?", BCRYPT.encode("another-pass"), phone);

        assertThat(get("/api/platform/auth/me", old).status()).isEqualTo(401);
        assertThat(post("/api/platform/auth/login", null, Map.of("phone", phone, "password", PASSWORD)).message())
                .isEqualTo("手机号或密码不对");
        String fresh = platformLogin(phone, "another-pass");
        assertThat(fresh).isNotEqualTo(old);
        assertThat(get("/api/platform/auth/me", fresh).status()).isEqualTo(200);
    }

    String token(String phone, String password) throws Exception {
        return ok(login(phone, password, Client.WEB)).path("token").asText();
    }
}
