package com.egg.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import com.egg.auth.AuthService.Client;
import com.egg.common.Role;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 停用公司（多租户方案第 8 节、MT-3 验收）：直接改库停用，平台页面还没有。
 * 停用后这家已登录的管理员和磅秤员下一次请求 401 并带原话，登录被拒并提示原话；账号本身的 enabled 与 token 不动，
 * 所以恢复后原来的 token 重新有效，原本单独停用的账号仍是停用。别家不受影响。
 */
@EnabledIfEnvironmentVariable(named = "EGG_TEST_DB_URL", matches = ".+")
class TenantDisableTest extends TenantDbTest {

    @Test
    void 停用公司后管理员和磅秤员都被退回_恢复后原登录照常_单独停用的账号仍停用() throws Exception {
        long company = newTenant("停用");
        long other = newTenant("对照");
        String adminPhone = newPhone();
        String scalePhone = newPhone();
        String offPhone = newPhone();
        String otherPhone = newPhone();
        newAccount(company, Role.ADMIN, adminPhone, true);
        newAccount(company, Role.SCALE, scalePhone, true);
        newAccount(company, Role.SCALE, offPhone, false);
        newAccount(other, Role.ADMIN, otherPhone, true);
        String admin = token(adminPhone, Client.WEB);
        String scale = token(scalePhone, Client.APP);
        String otherAdmin = token(otherPhone, Client.WEB);
        assertThat(get("/api/orders", admin).status()).isEqualTo(200);
        assertThat(get("/api/app/bootstrap", scale).status()).isEqualTo(200);
        List<Map<String, Object>> accountsBefore = accounts(company);

        setTenantEnabled(company, false);

        for (Res r : List.of(get("/api/orders", admin), get("/api/auth/me", admin), get("/api/app/bootstrap", scale))) {
            assertThat(r.status()).isEqualTo(401);
            assertThat(r.code()).isEqualTo("UNAUTHENTICATED");
            assertThat(r.message()).isEqualTo("公司账号已停用，请联系软件服务商");
        }
        for (Res r : List.of(login(adminPhone, PASSWORD, Client.WEB), login(scalePhone, PASSWORD, Client.APP))) {
            assertThat(r.code()).isEqualTo("BAD_CREDENTIALS");
            assertThat(r.message()).isEqualTo("公司账号已停用，请联系软件服务商");
        }
        // 不知道密码的人看不出这家停用了；单独停用的账号先报账号停用
        assertThat(login(adminPhone, "wrong-pass", Client.WEB).message()).isEqualTo("手机号或密码不对");
        assertThat(login(offPhone, PASSWORD, Client.APP).message()).isEqualTo("账号已停用，请联系管理员");
        assertThat(accounts(company)).as("停用公司不改账号的 enabled 与 token").isEqualTo(accountsBefore);
        assertThat(get("/api/orders", otherAdmin).status()).as("别家照常").isEqualTo(200);

        setTenantEnabled(company, true);

        assertThat(get("/api/orders", admin).status()).isEqualTo(200);
        assertThat(get("/api/app/bootstrap", scale).status()).isEqualTo(200);
        assertThat(login(offPhone, PASSWORD, Client.APP).message()).isEqualTo("账号已停用，请联系管理员");
    }

    List<Map<String, Object>> accounts(long tenant) {
        return jdbc.queryForList("SELECT id, enabled, token, token_pwd_hash FROM account WHERE tenant_id = ? ORDER BY id",
                tenant);
    }
}
