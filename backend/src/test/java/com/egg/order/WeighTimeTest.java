package com.egg.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.egg.archive.ArchiveService;
import com.egg.auth.AccountService;
import com.egg.auth.AuthConfig;
import com.egg.auth.AuthService;
import com.egg.auth.PlatformAuthService;
import com.egg.basics.BasePriceService;
import com.egg.basics.OptionService;
import com.egg.basics.SpecService;
import com.egg.common.CurrentUser;
import com.egg.common.GlobalExceptionHandler;
import com.egg.common.Role;
import com.egg.pricing.PricingRule;
import com.egg.pricing.PricingService;
import com.egg.pricing.PricingService.Result;
import com.egg.pricing.RuleService;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/**
 * 逐箱流水的称重时间（FB-13a）：APP 带来的时间原样存下，旧版 APP 不带就存空；Web 自建与补录的箱记录入时间，
 * Web 修改时原有的箱沿用原来的时间；逐箱流水接口把时间返回给 Web。
 * 走真实的控制器、登录拦截器与 JSON 转换，只把库换成内存里的一张 weigh_record 表（每个用例只有一张单）。
 */
class WeighTimeTest {

    static final long ORDER_ID = 7;
    static final String HEAD = "\"vendorId\":1,\"ruleId\":1,\"warehouseId\":1";

    AuthService auth = mock(AuthService.class);
    PurchaseOrderMapper orders = mock(PurchaseOrderMapper.class);
    WeighRecordMapper records = mock(WeighRecordMapper.class);
    PricingService pricing = mock(PricingService.class);
    ArchiveService archive = mock(ArchiveService.class);
    RuleService rules = mock(RuleService.class);
    List<WeighRecord> table = new ArrayList<>();
    PurchaseOrder saved;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(auth.byToken("admin")).thenReturn(new CurrentUser(1, "王会计", "13900002222", Role.ADMIN, 1));
        when(auth.byToken("scale")).thenReturn(new CurrentUser(2, "张师傅", "13900001111", Role.SCALE, 1));
        PricingRule rule = new PricingRule();
        rule.id = 1L;
        rule.productId = 1L;
        rule.specId = 2L;
        rule.enabled = true;
        when(rules.requireBuyRule(1)).thenReturn(rule);
        when(pricing.price(any())).thenReturn(new Result(0, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, List.of()));

        when(orders.insert(any(PurchaseOrder.class))).thenAnswer(inv -> {
            saved = inv.getArgument(0);
            saved.id = ORDER_ID;
            return 1;
        });
        when(orders.selectOne(any())).thenAnswer(inv -> saved);
        when(orders.selectById(ORDER_ID)).thenAnswer(inv -> saved);
        when(records.insert(any(WeighRecord.class))).thenAnswer(inv -> table.add(inv.getArgument(0)) ? 1 : 0);
        when(records.selectList(any())).thenAnswer(inv -> List.copyOf(table));
        when(records.delete(any())).thenAnswer(inv -> {
            int n = table.size();
            table.clear();
            return n;
        });

        TransactionTemplate tx = new TransactionTemplate(mock(PlatformTransactionManager.class));
        OrderService service = new OrderService(orders, records, pricing, mock(OptionService.class), archive, rules, tx);
        OrderQueryService query = new OrderQueryService(orders, records, pricing, archive, mock(SpecService.class),
                mock(AccountService.class), mock(BasePriceService.class));
        // 修改接口返回的单据详情不在这里核对
        OrderEditService edit = new OrderEditService(orders, records, archive, rules, mock(OrderQueryService.class), tx);

        AuthConfig config = new AuthConfig(auth, mock(PlatformAuthService.class));
        Interceptors interceptors = new Interceptors();
        config.addInterceptors(interceptors);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        config.addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new OrderController(mock(BatchService.class), service),
                        new OrderAdminController(query, edit))
                .addInterceptors(interceptors.all())
                .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
                .setControllerAdvice(new GlobalExceptionHandler())
                // 与 Spring Boot 的默认一致：时间写成字符串
                .setMessageConverters(new MappingJackson2HttpMessageConverter(Jackson2ObjectMapperBuilder.json()
                        .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build()))
                .build();
    }

    /** 取出 AuthConfig 注册的拦截器，原样装进 MockMvc。 */
    static class Interceptors extends InterceptorRegistry {
        HandlerInterceptor[] all() {
            return getInterceptors().stream().map(HandlerInterceptor.class::cast).toArray(HandlerInterceptor[]::new);
        }
    }

    ResultActions submit(String token, String boxes) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post("/api/orders").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"batchNo\":\"SG20261202-1\"," + HEAD + ",\"boxes\":[" + boxes + "]}"));
    }

    ResultActions boxes() throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get("/api/orders/" + ORDER_ID + "/records")
                .header("Authorization", "Bearer admin"));
    }

    static String appBox(int seq, String net, String weighedAt) {
        return "{\"seq\":" + seq + ",\"netJin\":" + net + ",\"tareJin\":2,\"tareName\":\"2号包装箱\",\"groupNo\":" + seq
                + ",\"groupK\":1" + (weighedAt == null ? "" : ",\"weighedAt\":\"" + weighedAt + "\"") + "}";
    }

    @Test
    void appBoxesKeepTheTimeTheyWereWeighedAndTheRecordsShowIt() throws Exception {
        submit("scale", appBox(1, "45.6", "2026-12-02T08:01:05") + "," + appBox(2, "46.2", "2026-12-02T08:01:31")
                + "," + appBox(3, "45.9", "2026-12-02T08:02:14")).andExpect(status().isOk());

        boxes().andExpect(status().isOk())
                .andExpect(jsonPath("$.boxes[0].weighedAt").value("2026-12-02T08:01:05"))
                .andExpect(jsonPath("$.boxes[1].weighedAt").value("2026-12-02T08:01:31"))
                .andExpect(jsonPath("$.boxes[2].weighedAt").value("2026-12-02T08:02:14"))
                .andExpect(jsonPath("$.boxes[2].tareName").value("2号包装箱"))
                .andExpect(jsonPath("$.boxes[2].tareJin").value(2));
    }

    @Test
    void anOlderAppThatSendsNoTimeStillSubmitsAndTheTimeStaysEmpty() throws Exception {
        submit("scale", appBox(1, "45.6", null) + "," + appBox(2, "46.2", null)).andExpect(status().isOk());

        assertThat(table).extracting(r -> r.weighedAt).containsExactly(null, null);
        boxes().andExpect(jsonPath("$.boxes[0].weighedAt").value(nullValue()))
                .andExpect(jsonPath("$.boxes[1].weighedAt").value(nullValue()));
    }

    @Test
    void boxesEnteredOnTheWebCarryTheEntryTime() throws Exception {
        LocalDateTime before = LocalDateTime.now();
        submit("admin", "{\"seq\":1,\"netJin\":46},{\"seq\":2,\"netJin\":46.5}").andExpect(status().isOk());
        LocalDateTime after = LocalDateTime.now();

        assertThat(table).hasSize(2).allSatisfy(r -> assertThat(r.weighedAt).isBetween(before, after));
    }

    /** Web 改单把整份流水带回来（抽屉照原样带回各箱字段），新加的箱没有时间。 */
    @Test
    void webEditKeepsEachBoxsTimeAndStampsTheBoxItAdds() throws Exception {
        submit("scale", appBox(1, "45.6", "2026-12-02T08:01:05") + "," + appBox(2, "46.2", null))
                .andExpect(status().isOk());

        LocalDateTime before = LocalDateTime.now();
        mvc.perform(MockMvcRequestBuilders.put("/api/orders/" + ORDER_ID).header("Authorization", "Bearer admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"bizDate\":\"2026-12-02\"," + HEAD + ",\"boxes\":["
                        + "{\"seq\":1,\"netJin\":45.6,\"tareJin\":2,\"tareName\":\"2号包装箱\",\"weighedAt\":\"2026-12-02T08:01:05\"},"
                        + "{\"seq\":2,\"netJin\":46,\"tareJin\":2,\"tareName\":\"2号包装箱\",\"manual\":true,\"rawJin\":46.2,\"weighedAt\":null},"
                        + "{\"seq\":3,\"netJin\":44,\"tareJin\":2,\"tareName\":\"2号包装箱\",\"manual\":true}]}"))
                .andExpect(status().isOk());
        LocalDateTime after = LocalDateTime.now();

        String json = boxes().andExpect(jsonPath("$.boxes[0].weighedAt").value("2026-12-02T08:01:05"))
                .andExpect(jsonPath("$.boxes[1].weighedAt").value(nullValue()))
                .andReturn().getResponse().getContentAsString();
        String added = JsonPath.read(json, "$.boxes[2].weighedAt");
        assertThat(LocalDateTime.parse(added)).isBetween(before, after);
    }
}
