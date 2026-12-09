package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;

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
        assertThat(row.path("chanjetFilled").asBoolean()).isFalse();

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
                "chanjetFilled");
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

    @Test
    void 好生意必填项都填了才算填齐() throws Exception {
        long id = ok(createTenant(uniqueName("好生意"), newPhone(), null)).path("tenant").path("id").asLong();

        jdbc.update("INSERT INTO tenant_chanjet (tenant_id, app_key, app_secret, book_id) VALUES (?, 'k', 's', 'b')", id);
        assertThat(row(id).path("chanjetFilled").asBoolean()).as("还缺软证书或 openToken").isFalse();

        jdbc.update("UPDATE tenant_chanjet SET certificate = 'c' WHERE tenant_id = ?", id);
        assertThat(row(id).path("chanjetFilled").asBoolean()).isTrue();

        jdbc.update("UPDATE tenant_chanjet SET book_id = '  ' WHERE tenant_id = ?", id);
        assertThat(row(id).path("chanjetFilled").asBoolean()).as("只有空格不算填了").isFalse();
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
