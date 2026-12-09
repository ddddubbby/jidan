package com.egg.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.egg.common.CurrentUser;
import com.egg.common.GlobalExceptionHandler;
import com.egg.common.Role;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/**
 * 多租户方案 9.3：新增磅秤员与重置密码可以带 password（6 至 20 位，不限字符），不带时照旧生成 6 位数字。
 * 真控制器、真 AccountService、真登录拦截器，只把库换成 mock；“存进库的密码”看传给 mapper 的 BCrypt。
 */
class AccountPasswordTest {

    static final long SCALE_ID = 7;

    AuthService auth = mock(AuthService.class);
    AccountMapper accounts = mock(AccountMapper.class);
    ObjectMapper json = new ObjectMapper();
    BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(auth.byToken("admin")).thenReturn(new CurrentUser(1, "王会计", "13900002222", Role.ADMIN, 1));
        Account scale = new Account();
        scale.id = SCALE_ID;
        scale.name = "张师傅";
        scale.phone = "13900001111";
        scale.role = Role.SCALE;
        scale.enabled = true;
        when(accounts.selectById(SCALE_ID)).thenReturn(scale);
        doAnswer(inv -> {
            ((Account) inv.getArgument(0)).id = 8L;
            return 1;
        }).when(accounts).insert(any(Account.class));

        AuthConfig config = new AuthConfig(auth, mock(PlatformAuthService.class));
        Interceptors interceptors = new Interceptors();
        config.addInterceptors(interceptors);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        config.addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new AccountController(new AccountService(accounts)))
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

    MockHttpServletResponse send(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer admin")).andReturn().getResponse();
    }

    MockHttpServletResponse create(String body) throws Exception {
        return send(MockMvcRequestBuilders.post("/api/accounts").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    MockHttpServletResponse reset(String body) throws Exception {
        return send(MockMvcRequestBuilders.post("/api/accounts/" + SCALE_ID + "/reset-password")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    JsonNode body(MockHttpServletResponse res) throws Exception {
        return json.readTree(res.getContentAsString());
    }

    String insertedHash() {
        ArgumentCaptor<Account> inserted = ArgumentCaptor.forClass(Account.class);
        verify(accounts).insert(inserted.capture());
        return inserted.getValue().passwordHash;
    }

    String revokedHash() {
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(accounts).changeAndRevoke(eq(SCALE_ID), hash.capture(), isNull(), eq(1L));
        return hash.getValue();
    }

    @Test
    void createWithoutPasswordStillGeneratesSixDigits() throws Exception {
        MockHttpServletResponse res = create("{\"name\":\"李师傅\",\"phone\":\"13900004444\"}");

        assertThat(res.getStatus()).isEqualTo(200);
        String password = body(res).get("password").asText();
        assertThat(password).matches("[1-9]\\d{5}");
        assertThat(body(res).at("/account/phone").asText()).isEqualTo("13900004444");
        assertThat(bcrypt.matches(password, insertedHash())).isTrue();
    }

    @Test
    void createWithOwnPasswordStoresAndReturnsIt() throws Exception {
        MockHttpServletResponse res = create("{\"name\":\"李师傅\",\"phone\":\"13900004444\",\"password\":\"abc12345\"}");

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(body(res).get("password").asText()).isEqualTo("abc12345");
        assertThat(bcrypt.matches("abc12345", insertedHash())).isTrue();
    }

    /** 6 位与 20 位两端，含中间的连续空格与英文符号。 */
    @Test
    void sixAndTwentyCharactersOfAnyKindAreAccepted() throws Exception {
        for (String password : List.of("a1 B-.", "pad  12", "Egg#2026_ok!pa$$-20x")) {
            String request = json.writeValueAsString(Map.of("password", password));

            MockHttpServletResponse res = reset(request);

            assertThat(res.getStatus()).as(password).isEqualTo(200);
            assertThat(body(res).get("password").asText()).isEqualTo(password);
        }
    }

    @Test
    void createRejectsPasswordShorterThanSixOrLongerThanTwenty() throws Exception {
        for (String password : List.of("12345", "123456789012345678901", "")) {
            MockHttpServletResponse res = create(
                    "{\"name\":\"李师傅\",\"phone\":\"13900004444\",\"password\":\"" + password + "\"}");

            assertThat(res.getStatus()).as(password).isEqualTo(400);
            assertThat(body(res).get("code").asText()).isEqualTo("INVALID");
            assertThat(body(res).get("message").asText()).isEqualTo("密码要 6 至 20 位");
        }
        verify(accounts, never()).insert(any(Account.class));
    }

    /** 显示一次的密码要能逐字照念照输：首尾空格、制表符、换行、全角空格、不换行空格、零宽字符、汉字都不行。 */
    @Test
    void untypablePasswordIsRejectedOnCreateAndReset() throws Exception {
        for (String password : List.of("      ", " \t \t \n ", " pad12", "pad12 ", "pad\t12", "pad\u300012",
                "\u3000\u3000\u3000\u3000\u3000\u3000", "pad\u00a012", "pad\u200b12", "称重员密码123")) {
            String field = json.writeValueAsString(password);

            MockHttpServletResponse created = create(
                    "{\"name\":\"李师傅\",\"phone\":\"13900004444\",\"password\":" + field + "}");
            MockHttpServletResponse reset = reset("{\"password\":" + field + "}");

            for (MockHttpServletResponse res : List.of(created, reset)) {
                assertThat(res.getStatus()).as(field).isEqualTo(400);
                assertThat(body(res).get("code").asText()).isEqualTo("INVALID");
                assertThat(body(res).get("message").asText()).isEqualTo("密码只能用字母、数字和英文符号，空格只能在中间");
            }
        }
        verify(accounts, never()).insert(any(Account.class));
        verify(accounts, never()).changeAndRevoke(anyLong(), any(), any(), anyLong());
    }

    /** 旧 Web 与 curl 的重置不带请求体：没有 Content-Type、没有正文。 */
    @Test
    void resetWithoutBodyStillGeneratesSixDigits() throws Exception {
        MockHttpServletResponse res = send(MockMvcRequestBuilders.post("/api/accounts/" + SCALE_ID + "/reset-password"));

        assertThat(res.getStatus()).isEqualTo(200);
        String password = body(res).get("password").asText();
        assertThat(password).matches("[1-9]\\d{5}");
        assertThat(bcrypt.matches(password, revokedHash())).isTrue();
    }

    /** 旧 Web 的 http.post 不给正文时发的是 {}。 */
    @Test
    void resetWithEmptyObjectStillGeneratesSixDigits() throws Exception {
        MockHttpServletResponse res = reset("{}");

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(body(res).get("password").asText()).matches("[1-9]\\d{5}");
    }

    @Test
    void resetWithOwnPasswordStoresItAndRevokesLogins() throws Exception {
        MockHttpServletResponse res = reset("{\"password\":\"new-pass-9\"}");

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(body(res).get("password").asText()).isEqualTo("new-pass-9");
        // changeAndRevoke 在同一条 UPDATE 里清空 token，该磅秤员所有设备的登录失效
        assertThat(bcrypt.matches("new-pass-9", revokedHash())).isTrue();
    }

    @Test
    void resetRejectsShortPasswordWithoutTouchingTheAccount() throws Exception {
        MockHttpServletResponse res = reset("{\"password\":\"12345\"}");

        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(body(res).get("code").asText()).isEqualTo("INVALID");
        assertThat(body(res).get("message").asText()).isEqualTo("密码要 6 至 20 位");
        verify(accounts, never()).changeAndRevoke(anyLong(), any(), any(), anyLong());
    }
}
