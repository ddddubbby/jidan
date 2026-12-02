package com.egg.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import com.egg.auth.AuthConfig;
import com.egg.auth.AuthService;
import com.egg.basics.BasePriceController;
import com.egg.basics.BasePriceService;
import com.egg.common.CurrentUser;
import com.egg.common.GlobalExceptionHandler;
import com.egg.common.Role;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/**
 * 规则行情价接口只给管理员（开发规格 5.2）：磅秤员调它得到 403。基准价接口 FB-1 起磅秤员也能调（见 ScaleBasePriceTest），
 * 规则行情价不跟着放开，手机上改规则的行情价是 FB-4 的事。
 * 规则的其余接口仍是管理员与磅秤员都能调（磅秤员在 APP 里改系数与每箱损耗）。走真实的登录拦截器。
 */
class RulePriceAccessTest {

    static final String RULE_PRICE = "{\"date\":\"2026-12-01\",\"price\":2}";
    static final String BASE_PRICE = "{\"date\":\"2026-12-01\",\"specId\":2,\"price\":182}";

    AuthService auth = mock(AuthService.class);
    RuleService rules = mock(RuleService.class);
    BasePriceService basePrices = mock(BasePriceService.class);
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(auth.byToken("admin")).thenReturn(new CurrentUser(1, "王会计", "13900002222", Role.ADMIN));
        when(auth.byToken("scale")).thenReturn(new CurrentUser(2, "张师傅", "13900001111", Role.SCALE));
        AuthConfig config = new AuthConfig(auth);
        Interceptors interceptors = new Interceptors();
        config.addInterceptors(interceptors);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        config.addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new RuleController(rules), new BasePriceController(basePrices))
                .addInterceptors(interceptors.all())
                .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    /** 取出 AuthConfig 注册的拦截器，原样装进 MockMvc。 */
    static class Interceptors extends InterceptorRegistry {
        HandlerInterceptor[] all() {
            return getInterceptors().stream().map(HandlerInterceptor.class::cast).toArray(HandlerInterceptor[]::new);
        }
    }

    MockHttpServletResponse put(String path, String token, String body) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.put(path).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    @Test
    void scaleIsRefusedARulesPrice() throws Exception {
        MockHttpServletResponse rulePrice = put("/api/rules/1/price", "scale", RULE_PRICE);

        assertThat(rulePrice.getStatus()).isEqualTo(403);
        assertThat(rulePrice.getContentAsString()).contains("WRONG_CLIENT");
        verify(rules, never()).setPrice(anyLong(), any(), any(), any());
    }

    /** FB-1：同一个磅秤员，改基准价放行，改规则行情价仍被拒。 */
    @Test
    void scaleNowSavesABasePrice() throws Exception {
        assertThat(put("/api/base-prices", "scale", BASE_PRICE).getStatus()).isEqualTo(200);
        verify(basePrices).save(any(), anyLong(), any(), any());
    }

    @Test
    void adminSetsARulesPrice() throws Exception {
        assertThat(put("/api/rules/1/price", "admin", RULE_PRICE).getStatus()).isEqualTo(200);
        verify(rules).setPrice(anyLong(), any(), any(), any());
    }

    @Test
    void scaleStillEditsCoefficients() throws Exception {
        assertThat(put("/api/rules/1", "scale", "{\"coef\":0.5}").getStatus()).isEqualTo(200);
    }
}
