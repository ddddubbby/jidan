package com.egg.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.egg.auth.AccountController;
import com.egg.auth.AccountService;
import com.egg.auth.AuthConfig;
import com.egg.auth.AuthController;
import com.egg.auth.AuthService;
import com.egg.auth.PlatformAuthController;
import com.egg.auth.PlatformAuthService;
import com.egg.chanjet.TenantChanjetSettings.ChanjetForm;
import com.egg.common.CurrentUser;
import com.egg.common.GlobalExceptionHandler;
import com.egg.common.PlatformUser;
import com.egg.common.Role;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/**
 * 平台与公司两种登录互不通用（多租户方案 9.1）：平台接口只认平台管理员的 token，公司的 token 和不带 token 都回 401；
 * 平台的 token 调公司接口也回 401。走真实的登录拦截器，服务层是 mock；连库的行为见 tenant 包的 PlatformTenantTest。
 */
class PlatformAccessTest {

    static final String NEW_TENANT = "{\"name\":\"演示公司二\",\"admin\":{\"name\":\"钱会计\",\"phone\":\"13900004444\"}}";

    /** 全部平台接口（登录除外）。 */
    static final List<Call> PLATFORM_CALLS = List.of(
            new Call(HttpMethod.GET, "/api/platform/auth/me", null),
            new Call(HttpMethod.GET, "/api/platform/tenants", null),
            new Call(HttpMethod.POST, "/api/platform/tenants", NEW_TENANT),
            new Call(HttpMethod.PUT, "/api/platform/tenants/2", "{\"name\":\"新名称\"}"),
            new Call(HttpMethod.PUT, "/api/platform/tenants/2/enabled", "{\"enabled\":false}"),
            new Call(HttpMethod.GET, "/api/platform/tenants/2/admins", null),
            new Call(HttpMethod.POST, "/api/platform/tenants/2/admins", "{\"name\":\"孙会计\",\"phone\":\"13900005555\"}"),
            new Call(HttpMethod.POST, "/api/platform/tenants/2/admins/5/reset-password", null),
            new Call(HttpMethod.PUT, "/api/platform/tenants/2/admins/5/enabled", "{\"enabled\":false}"),
            new Call(HttpMethod.GET, "/api/platform/tenants/2/chanjet", null),
            new Call(HttpMethod.PUT, "/api/platform/tenants/2/chanjet", "{\"mode\":\"fake\",\"bookId\":\"b\"}"));

    record Call(HttpMethod method, String path, String body) {
    }

    record Res(int status, JsonNode body) {
        String code() {
            return body.path("code").asText();
        }

        String message() {
            return body.path("message").asText();
        }
    }

    final ObjectMapper json = new ObjectMapper();
    AuthService auth = mock(AuthService.class);
    PlatformAuthService platformAuth = mock(PlatformAuthService.class);
    PlatformTenantService tenants = mock(PlatformTenantService.class);
    AccountService accounts = mock(AccountService.class);
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(auth.byToken("admin")).thenReturn(new CurrentUser(1, "王会计", "13900002222", Role.ADMIN, 1));
        when(auth.byToken("scale")).thenReturn(new CurrentUser(2, "张师傅", "13900001111", Role.SCALE, 1));
        when(platformAuth.byToken("platform")).thenReturn(new PlatformUser(9, "平台管理员", "13900009999"));
        AuthConfig config = new AuthConfig(auth, platformAuth);
        Interceptors interceptors = new Interceptors();
        config.addInterceptors(interceptors);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        config.addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new PlatformTenantController(tenants), new PlatformAuthController(platformAuth),
                        new AuthController(auth), new AccountController(accounts))
                .addInterceptors(interceptors.all())
                .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    static class Interceptors extends InterceptorRegistry {
        HandlerInterceptor[] all() {
            return getInterceptors().stream().map(HandlerInterceptor.class::cast).toArray(HandlerInterceptor[]::new);
        }
    }

    Res send(Call c, String token) throws Exception {
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.request(c.method(), c.path());
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (c.body() != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(c.body());
        }
        MockHttpServletResponse res = mvc.perform(req).andReturn().getResponse();
        String text = res.getContentAsString(StandardCharsets.UTF_8);
        return new Res(res.getStatus(), text.isEmpty() ? json.nullNode() : json.readTree(text));
    }

    @Test
    void 不带token和公司的token调平台接口都回401_一个也不执行() throws Exception {
        for (String token : new String[] {null, "admin", "scale", "not-a-token"}) {
            for (Call c : PLATFORM_CALLS) {
                Res r = send(c, token);
                assertThat(r.status()).as("%s %s 用 %s", c.method(), c.path(), token).isEqualTo(401);
                assertThat(r.code()).isEqualTo("UNAUTHENTICATED");
            }
        }
        verifyNoInteractions(tenants);
    }

    @Test
    void 平台的token调公司接口回401() throws Exception {
        for (Call c : List.of(new Call(HttpMethod.GET, "/api/auth/me", null), new Call(HttpMethod.GET, "/api/accounts", null))) {
            Res r = send(c, "platform");
            assertThat(r.status()).as("%s", c.path()).isEqualTo(401);
            assertThat(r.code()).isEqualTo("UNAUTHENTICATED");
        }
        verifyNoInteractions(accounts);
    }

    @Test
    void 平台的token调平台接口放行_知道是哪位平台管理员() throws Exception {
        Res me = send(PLATFORM_CALLS.get(0), "platform");
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().path("name").asText()).isEqualTo("平台管理员");

        assertThat(send(new Call(HttpMethod.POST, "/api/platform/tenants", NEW_TENANT), "platform").status()).isEqualTo(200);
        verify(tenants).create("演示公司二", "钱会计", "13900004444", null, 9L);

        assertThat(send(new Call(HttpMethod.PUT, "/api/platform/tenants/2/enabled", "{\"enabled\":false}"), "platform").status())
                .isEqualTo(200);
        verify(tenants).setEnabled(2L, false, 9L);

        assertThat(send(PLATFORM_CALLS.get(PLATFORM_CALLS.size() - 1), "platform").status()).isEqualTo(200);
        verify(tenants).saveChanjet(2L, new ChanjetForm("fake", null, null, "b", null, null, null, null));
    }

    @Test
    void 平台登录不用token() throws Exception {
        Res r = send(new Call(HttpMethod.POST, "/api/platform/auth/login", "{\"phone\":\"13900009999\",\"password\":\"x\"}"), null);
        assertThat(r.status()).isEqualTo(200);
        verify(platformAuth).login("13900009999", "x");
    }

    /** 与租户 Web 的磅秤员密码同一条规则、同一句原话（AccountController）。 */
    @Test
    void 自定义密码不合规则时说明原因() throws Exception {
        String[][] cases = {
                {"12345", "密码要 6 至 20 位"},
                {"123456789012345678901", "密码要 6 至 20 位"},
                {" abc123", "密码只能用字母、数字和英文符号，空格只能在中间"},
                {"abc123 ", "密码只能用字母、数字和英文符号，空格只能在中间"},
                {"密码abc123", "密码只能用字母、数字和英文符号，空格只能在中间"},
                {"abc\t123", "密码只能用字母、数字和英文符号，空格只能在中间"},
        };
        for (String[] c : cases) {
            String password = json.writeValueAsString(c[0]);
            for (Call call : List.of(
                    new Call(HttpMethod.POST, "/api/platform/tenants",
                            "{\"name\":\"公司\",\"admin\":{\"name\":\"钱会计\",\"phone\":\"13900004444\",\"password\":" + password + "}}"),
                    new Call(HttpMethod.POST, "/api/platform/tenants/2/admins",
                            "{\"name\":\"钱会计\",\"phone\":\"13900004444\",\"password\":" + password + "}"),
                    new Call(HttpMethod.POST, "/api/platform/tenants/2/admins/5/reset-password", "{\"password\":" + password + "}"))) {
                Res r = send(call, "platform");
                assertThat(r.status()).as("%s %s", call.path(), c[0]).isEqualTo(400);
                assertThat(r.code()).isEqualTo("INVALID");
                assertThat(r.message()).as("%s %s", call.path(), c[0]).isEqualTo(c[1]);
            }
        }
        verifyNoInteractions(tenants);
    }

    @Test
    void 合规的自定义密码原样交给服务_不带时由服务生成() throws Exception {
        send(new Call(HttpMethod.POST, "/api/platform/tenants/2/admins/5/reset-password", "{\"password\":\"Egg 2026!\"}"), "platform");
        verify(tenants).resetAdminPassword(2L, 5L, "Egg 2026!");

        send(new Call(HttpMethod.POST, "/api/platform/tenants/3/admins/6/reset-password", null), "platform");
        verify(tenants).resetAdminPassword(3L, 6L, null);
    }
}
