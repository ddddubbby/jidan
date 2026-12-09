package com.egg.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.egg.auth.AuthConfig;
import com.egg.auth.AuthService;
import com.egg.basics.BasePrice;
import com.egg.basics.BasePriceController;
import com.egg.basics.BasePriceMapper;
import com.egg.basics.BasePriceService;
import com.egg.basics.OptionService;
import com.egg.basics.Spec;
import com.egg.basics.SpecService;
import com.egg.basics.TareBoxMapper;
import com.egg.common.CurrentUser;
import com.egg.common.GlobalExceptionHandler;
import com.egg.common.Role;
import com.egg.pricing.PricingService.PriceSource;
import com.egg.pricing.PricingService.Request;
import com.egg.pricing.PricingService.Result;
import com.egg.pricing.RulePriceAccessTest.Interceptors;
import com.egg.pricing.RulePriceSpecTest.InMemoryRulePrices;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

/**
 * FB-1：磅秤员在 APP 上改今日基准价。走真实的登录拦截器和 {@link BasePriceService}、{@link RuleService}、{@link PricingService}，
 * 只把两张价格表换成内存里的替身，所以“复位”与“按新价算”是真代码在跑。
 * <p>
 * 验收场景：今日 360 枚/箱 基准价 180；规则 1 单独改为 170（0.2.2-1.2）；规则 3 跟随基准价。
 * 待审核单是 v7 第 6 章李四的 10 箱：均重 92 斤、标准 90 斤、系数 0.5，价差 +1 元/箱。
 */
class ScaleBasePriceTest {

    static final long SPEC = 2;
    static final long RULE_1 = 1;
    static final long RULE_3 = 3;
    static final long ADMIN = 1;
    static final long SCALE = 2;
    static final LocalDate TODAY = LocalDate.now();
    static final List<BigDecimal> LI_SI = Stream.of("93", "91.6", "92", "92", "92", "91.2", "91.2", "91.2", "91.2", "95.6")
            .map(BigDecimal::new).toList();

    /** base_price 表的替身：今日各规格一行，记下谁改的。 */
    final Map<Long, BasePrice> basePriceRows = new HashMap<>();
    final InMemoryRulePrices rulePrices = new InMemoryRulePrices();
    RuleService rules;
    PricingService pricing;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        Spec spec = new Spec();
        spec.id = SPEC;
        spec.name = "360枚/箱";
        spec.stdNetJin = new BigDecimal("90");
        spec.enabled = true;
        SpecService specs = mock(SpecService.class);
        when(specs.get(SPEC)).thenReturn(spec);
        when(specs.list()).thenReturn(List.of(spec));
        when(specs.listEnabled()).thenReturn(List.of(spec));

        PricingRuleMapper ruleMapper = mock(PricingRuleMapper.class);
        PricingRule rule1 = rule(RULE_1, "粉蛋李四收购定价方案");
        PricingRule rule3 = rule(RULE_3, "粉蛋360通用收购方案");
        when(ruleMapper.selectById(RULE_1)).thenReturn(rule1);
        when(ruleMapper.selectById(RULE_3)).thenReturn(rule3);
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule1, rule3));

        BasePriceMapper basePrices = basePriceTable();
        OptionService options = mock(OptionService.class);
        when(options.get("round.mode")).thenReturn("half");
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(ResultSetExtractor.class)))
                .thenReturn(Map.of(7L, "粉蛋"));

        rules = new RuleService(ruleMapper, specs, mock(TareBoxMapper.class), basePrices, rulePrices, jdbc);
        pricing = new PricingService(specs, basePrices, options, ruleMapper, rulePrices);

        AuthService auth = mock(AuthService.class);
        when(auth.byToken("admin")).thenReturn(new CurrentUser(ADMIN, "王会计", "13900002222", Role.ADMIN, 1));
        when(auth.byToken("scale")).thenReturn(new CurrentUser(SCALE, "张师傅", "13900001111", Role.SCALE, 1));
        AuthConfig config = new AuthConfig(auth);
        Interceptors interceptors = new Interceptors();
        config.addInterceptors(interceptors);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        config.addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new BasePriceController(new BasePriceService(basePrices, specs)))
                .addInterceptors(interceptors.all())
                .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // 前提：管理员在 Web 录了今日 180，又把规则 1 单独改成 170
        basePrices.upsert(TODAY, SPEC, new BigDecimal("180"), ADMIN, LocalDateTime.now());
        rules.setPrice(RULE_1, TODAY, new BigDecimal("170"), ADMIN);
    }

    static PricingRule rule(long id, String name) {
        PricingRule r = new PricingRule();
        r.id = id;
        r.name = name;
        r.kind = "BUY";
        r.productId = 7L;
        r.specId = SPEC;
        r.lossJin = BigDecimal.ZERO;
        r.coef = new BigDecimal("0.5");
        r.enabled = true;
        return r;
    }

    /** base_price 表的替身：按（日期, 规格）覆盖；复位删的是内存里的 rule_price 行，与 SQL 一样按日期、规格删。 */
    BasePriceMapper basePriceTable() {
        BasePriceMapper m = mock(BasePriceMapper.class);
        doAnswer(inv -> {
            BasePrice p = new BasePrice();
            p.priceDate = inv.getArgument(0);
            p.specId = inv.getArgument(1);
            p.basePrice = inv.getArgument(2);
            p.updatedBy = inv.getArgument(3);
            basePriceRows.put(p.specId, p);
            return null;
        }).when(m).upsert(any(), anyLong(), any(), any(), any());
        when(m.selectList(any())).thenAnswer(inv -> List.copyOf(basePriceRows.values()));
        when(m.selectOne(any())).thenAnswer(inv -> basePriceRows.get(SPEC));
        when(m.resetRules(any(), anyLong())).thenAnswer(inv -> {
            LocalDate date = inv.getArgument(0);
            long specId = inv.getArgument(1);
            List<String> gone = rulePrices.rows.entrySet().stream()
                    .filter(e -> e.getValue().priceDate.equals(date) && e.getValue().specId == specId)
                    .map(Map.Entry::getKey).toList();
            gone.forEach(rulePrices.rows::remove);
            return gone.size();
        });
        when(m.countRules(SPEC)).thenReturn(2);
        return m;
    }

    MockHttpServletResponse send(MockHttpServletRequestBuilder req, String token) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + token)).andReturn().getResponse();
    }

    MockHttpServletResponse putPrice(String token, String price) throws Exception {
        String body = "{\"date\":\"" + TODAY + "\",\"specId\":" + SPEC + ",\"price\":" + price + "}";
        return send(MockMvcRequestBuilders.put("/api/base-prices").contentType(MediaType.APPLICATION_JSON).content(body),
                token);
    }

    static JsonNode json(MockHttpServletResponse res) throws Exception {
        return new ObjectMapper().readTree(res.getContentAsString());
    }

    /** 今日、用规则 1 的待审核单：审核前每次打开都按当前规则与行情价重算（WEB-08）。 */
    Result pendingLiSiOrder() {
        return pricing.price(new Request(RULE_1, SPEC, TODAY, LI_SI));
    }

    @Test
    void scaleReadsTodaysBasePrices() throws Exception {
        MockHttpServletResponse today = send(MockMvcRequestBuilders.get("/api/base-prices"), "scale");

        assertThat(today.getStatus()).isEqualTo(200);
        assertThat(json(today).path("items").get(0).path("price").decimalValue()).isEqualByComparingTo("180");
    }

    @Test
    void beforeTheChangeRule1OrderUsesItsOwnPrice() {
        Result before = pendingLiSiOrder();

        assertThat(before.basePrice()).isEqualByComparingTo("170");
        assertThat(before.basePriceSource()).isEqualTo(PriceSource.RULE);
        assertThat(before.unitPrice()).isEqualByComparingTo("171");
        assertThat(before.amount()).isEqualByComparingTo("1710");
    }

    @Test
    void scaleRaisesTodayTo185AndRule1AndItsPendingOrderFollow() throws Exception {
        MockHttpServletResponse saved = putPrice("scale", "185");

        assertThat(saved.getStatus()).isEqualTo(200);
        JsonNode item = json(saved);
        assertThat(item.path("price").decimalValue()).isEqualByComparingTo("185");
        assertThat(item.path("resetCount").asInt()).isEqualTo(1);
        assertThat(item.path("ruleCount").asInt()).isEqualTo(2);

        // Web「每日基准价」读到的今日价，记的是磅秤员改的
        assertThat(basePriceRows.get(SPEC).basePrice).isEqualByComparingTo("185");
        assertThat(basePriceRows.get(SPEC).updatedBy).isEqualTo(SCALE);
        // 规则 1 的行情价复位，两条规则今日都按 185
        assertThat(rules.get(RULE_1).ownPrice()).isNull();
        assertThat(rules.get(RULE_1).basePrice()).isEqualByComparingTo("185");
        assertThat(rules.get(RULE_3).ownPrice()).isNull();
        // 待审核单按 185 重算：185 + 1 = 186 元/箱，10 箱 1860 元
        Result after = pendingLiSiOrder();
        assertThat(after.basePrice()).isEqualByComparingTo("185");
        assertThat(after.basePriceSource()).isEqualTo(PriceSource.BASE);
        assertThat(after.unitPrice()).isEqualByComparingTo("186");
        assertThat(after.amount()).isEqualByComparingTo("1860");
    }

    /** APP 把这句原样给磅秤员看；不合规的价什么都不改。 */
    @Test
    void scaleGetsTheSameValidationAsTheWeb() throws Exception {
        MockHttpServletResponse threeDecimals = putPrice("scale", "185.555");
        MockHttpServletResponse zero = putPrice("scale", "0");

        assertThat(threeDecimals.getStatus()).isEqualTo(400);
        assertThat(json(threeDecimals).path("code").asText()).isEqualTo("INVALID");
        assertThat(json(threeDecimals).path("message").asText()).isEqualTo("基准价最多两位小数");
        assertThat(json(zero).path("message").asText()).isEqualTo("基准价必须大于 0");
        assertThat(basePriceRows.get(SPEC).basePrice).isEqualByComparingTo("180");
        assertThat(pendingLiSiOrder().unitPrice()).isEqualByComparingTo("171");
    }

    @Test
    void adminStillSavesBasePrices() throws Exception {
        assertThat(putPrice("admin", "182").getStatus()).isEqualTo(200);
        assertThat(basePriceRows.get(SPEC).updatedBy).isEqualTo(ADMIN);
    }

    @Test
    void notSignedInIsStillRefused() throws Exception {
        MockHttpServletResponse res = send(MockMvcRequestBuilders.get("/api/base-prices"), "nobody");

        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(json(res).path("code").asText()).isEqualTo("UNAUTHENTICATED");
    }
}
