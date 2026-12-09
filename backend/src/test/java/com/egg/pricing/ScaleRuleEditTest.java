package com.egg.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import com.egg.basics.TareBox;
import com.egg.basics.TareBoxController;
import com.egg.basics.TareBoxMapper;
import com.egg.basics.TareBoxService;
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
 * FB-4：磅秤员在 APP 规则弹层改这条规则的包装箱、换算系数与今日行情价。走真实的登录拦截器和 {@link RuleService}、
 * {@link BasePriceService}、{@link PricingService}，规则、包装箱与两张价格表换成内存里的替身。
 * <p>
 * 验收前提：规则 1 用 2号包装箱、系数 0.5，今日行情跟随 360 枚/箱 的基准价 180。
 * 待审核单是 v7 第 6 章李四的 10 箱：均重 92 斤、标准 90 斤，尾差 2 斤。
 */
class ScaleRuleEditTest {

    static final long SPEC = 2;
    static final long RULE_1 = 1;
    static final long BOX_1 = 1;
    static final long BOX_2 = 2;
    static final long ADMIN = 1;
    static final long SCALE = 2;
    static final LocalDate TODAY = LocalDate.now();
    static final List<BigDecimal> LI_SI = Stream.of("93", "91.6", "92", "92", "92", "91.2", "91.2", "91.2", "91.2", "95.6")
            .map(BigDecimal::new).toList();

    final Map<Long, BasePrice> basePriceRows = new HashMap<>();
    final InMemoryRulePrices rulePrices = new InMemoryRulePrices();
    final PricingRule rule1 = ScaleBasePriceTest.rule(RULE_1, "粉蛋李四收购定价方案");
    final TareBoxService tareService = mock(TareBoxService.class);
    RuleService rules;
    PricingService pricing;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        rule1.tareBoxId = BOX_2;
        Spec spec = new Spec();
        spec.id = SPEC;
        spec.name = "360枚/箱";
        spec.stdNetJin = new BigDecimal("90");
        spec.enabled = true;
        SpecService specs = mock(SpecService.class);
        when(specs.get(SPEC)).thenReturn(spec);
        when(specs.list()).thenReturn(List.of(spec));

        // 规则表：改了就是这一个对象，updateById 不用另存
        PricingRuleMapper ruleMapper = mock(PricingRuleMapper.class);
        when(ruleMapper.selectById(RULE_1)).thenReturn(rule1);
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule1));

        TareBoxMapper tares = mock(TareBoxMapper.class);
        TareBox box1 = box(BOX_1, "1号包装箱", "3");
        TareBox box2 = box(BOX_2, "2号包装箱", "4");
        when(tares.selectById(BOX_1)).thenReturn(box1);
        when(tares.selectById(BOX_2)).thenReturn(box2);
        when(tares.selectList(any())).thenReturn(List.of(box1, box2));
        when(tareService.list()).thenReturn(List.of(box1, box2));

        BasePriceMapper basePrices = basePriceTable();
        OptionService options = mock(OptionService.class);
        when(options.get("round.mode")).thenReturn("half");
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(ResultSetExtractor.class)))
                .thenReturn(Map.of(7L, "粉蛋"));
        when(jdbc.queryForObject(anyString(), anyMap(), eq(Integer.class))).thenReturn(1);

        rules = new RuleService(ruleMapper, specs, tares, basePrices, rulePrices, jdbc);
        pricing = new PricingService(specs, basePrices, options, ruleMapper, rulePrices);

        AuthService auth = mock(AuthService.class);
        when(auth.byToken("admin")).thenReturn(new CurrentUser(ADMIN, "王会计", "13900002222", Role.ADMIN, 1));
        when(auth.byToken("scale")).thenReturn(new CurrentUser(SCALE, "张师傅", "13900001111", Role.SCALE, 1));
        AuthConfig config = new AuthConfig(auth);
        Interceptors interceptors = new Interceptors();
        config.addInterceptors(interceptors);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        config.addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders
                .standaloneSetup(new RuleController(rules), new BasePriceController(new BasePriceService(basePrices, specs)),
                        new TareBoxController(tareService))
                .addInterceptors(interceptors.all())
                .setCustomArgumentResolvers(resolvers.toArray(HandlerMethodArgumentResolver[]::new))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // 前提：今日 360 枚/箱 基准价 180，规则 1 跟随
        basePrices.upsert(TODAY, SPEC, new BigDecimal("180"), ADMIN, LocalDateTime.now());
    }

    static TareBox box(long id, String name, String jin) {
        TareBox t = new TareBox();
        t.id = id;
        t.name = name;
        t.tareJin = new BigDecimal(jin);
        t.hotkey = true;
        t.enabled = true;
        return t;
    }

    /** base_price 表的替身，复位删内存里的 rule_price 行（同 ScaleBasePriceTest）。 */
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
        when(m.countRules(SPEC)).thenReturn(1);
        return m;
    }

    MockHttpServletResponse send(MockHttpServletRequestBuilder req, String token) throws Exception {
        return mvc.perform(req.header("Authorization", "Bearer " + token)).andReturn().getResponse();
    }

    MockHttpServletResponse put(String path, String token, String body) throws Exception {
        return send(MockMvcRequestBuilders.put(path).contentType(MediaType.APPLICATION_JSON).content(body), token);
    }

    static JsonNode json(MockHttpServletResponse res) throws Exception {
        return new ObjectMapper().readTree(res.getContentAsString());
    }

    /** 今日、用规则 1 的待审核单：审核前每次打开都按当前规则与行情价重算（WEB-08）。 */
    Result pendingLiSiOrder() {
        return pricing.price(new Request(RULE_1, SPEC, TODAY, LI_SI));
    }

    @Test
    void scaleChangesBoxCoefAndTodaysPriceAsInTheAcceptance() throws Exception {
        assertThat(pendingLiSiOrder().unitPrice()).isEqualByComparingTo("181");

        // APP 先存包装箱与系数，再存今日行情价（不带日期）
        MockHttpServletResponse rule = put("/api/rules/1", "scale", "{\"tareBoxId\":1,\"coef\":0.6}");
        MockHttpServletResponse price = put("/api/rules/1/price", "scale", "{\"price\":170.00}");

        assertThat(rule.getStatus()).isEqualTo(200);
        assertThat(json(rule).path("tareName").asText()).isEqualTo("1号包装箱");
        assertThat(json(rule).path("tareJin").decimalValue()).isEqualByComparingTo("3");
        assertThat(price.getStatus()).isEqualTo(200);
        assertThat(json(price).path("ownPrice").decimalValue()).isEqualByComparingTo("170");
        assertThat(json(price).path("basePrice").decimalValue()).isEqualByComparingTo("180");

        // Web 规则页读到的：1号包装箱、0.6，今日行情 170（单独改过）；改的人记磅秤员
        RuleService.RuleView view = rules.get(RULE_1);
        assertThat(view.tareBoxId()).isEqualTo(BOX_1);
        assertThat(view.coef()).isEqualByComparingTo("0.6");
        assertThat(view.ownPrice()).isEqualByComparingTo("170");
        assertThat(rule1.updatedBy).isEqualTo(SCALE);
        assertThat(rulePrices.rows.values()).singleElement().satisfies(p -> {
            assertThat(p.priceDate).isEqualTo(TODAY);
            assertThat(p.updatedBy).isEqualTo(SCALE);
        });
        // 待审核单按 170 与 0.6 重算：170 + 0.6 × 2 = 171.2 元/箱，10 箱 1712 元
        Result after = pendingLiSiOrder();
        assertThat(after.basePrice()).isEqualByComparingTo("170");
        assertThat(after.basePriceSource()).isEqualTo(PriceSource.RULE);
        assertThat(after.unitPrice()).isEqualByComparingTo("171.2");
        assertThat(after.amount()).isEqualByComparingTo("1712");
    }

    /** 0.2.2-1.2 照旧：磅秤员单独改的价，同规格基准价一保存就复位。 */
    @Test
    void aBasePriceSaveStillResetsThePriceTheScaleSet() throws Exception {
        put("/api/rules/1/price", "scale", "{\"price\":170.00}");
        MockHttpServletResponse base = put("/api/base-prices", "scale",
                "{\"date\":\"" + TODAY + "\",\"specId\":" + SPEC + ",\"price\":182.00}");

        assertThat(base.getStatus()).isEqualTo(200);
        assertThat(rules.get(RULE_1).ownPrice()).isNull();
        assertThat(pendingLiSiOrder().unitPrice()).isEqualByComparingTo("183");
    }

    /** 输入框清空：price 不传，改回跟随基准价。 */
    @Test
    void scaleRevertsToFollowingTheBasePrice() throws Exception {
        put("/api/rules/1/price", "scale", "{\"price\":170.00}");
        MockHttpServletResponse follow = put("/api/rules/1/price", "scale", "{}");

        assertThat(follow.getStatus()).isEqualTo(200);
        assertThat(json(follow).path("ownPrice").isNull()).isTrue();
        assertThat(rules.get(RULE_1).ownPrice()).isNull();
        assertThat(pendingLiSiOrder().unitPrice()).isEqualByComparingTo("181");
    }

    /** APP 把这句原样给磅秤员看；不合规的价什么都不改。 */
    @Test
    void scaleGetsTheSameValidationAsTheWeb() throws Exception {
        MockHttpServletResponse threeDecimals = put("/api/rules/1/price", "scale", "{\"price\":170.555}");
        MockHttpServletResponse zero = put("/api/rules/1/price", "scale", "{\"price\":0}");
        MockHttpServletResponse coef = put("/api/rules/1", "scale", "{\"coef\":0.12345}");

        assertThat(threeDecimals.getStatus()).isEqualTo(400);
        assertThat(json(threeDecimals).path("message").asText()).isEqualTo("行情价最多两位小数");
        assertThat(json(zero).path("message").asText()).isEqualTo("行情价必须大于 0");
        assertThat(json(coef).path("message").asText()).isEqualTo("换算系数最多四位小数");
        assertThat(rulePrices.rows).isEmpty();
        assertThat(rule1.coef).isEqualByComparingTo("0.5");
    }

    /** 包装箱列表磅秤员能读（规则弹层从这里选），新建、修改仍只给管理员。 */
    @Test
    void scaleReadsTheBoxesButCannotWriteThem() throws Exception {
        MockHttpServletResponse list = send(MockMvcRequestBuilders.get("/api/tares"), "scale");
        MockHttpServletResponse create = send(MockMvcRequestBuilders.post("/api/tares")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"4号包装箱\",\"tareJin\":6}"), "scale");
        MockHttpServletResponse update = put("/api/tares/1", "scale", "{\"tareJin\":3.5}");

        assertThat(list.getStatus()).isEqualTo(200);
        assertThat(json(list).findValuesAsText("name")).containsExactly("1号包装箱", "2号包装箱");
        assertThat(create.getStatus()).isEqualTo(403);
        assertThat(json(create).path("code").asText()).isEqualTo("WRONG_CLIENT");
        assertThat(update.getStatus()).isEqualTo(403);
        verify(tareService, never()).create(any(), any(), any(), any());
        verify(tareService, never()).update(anyLong(), any(), any(), any(), any(), any());
        assertThat(put("/api/tares/1", "admin", "{\"tareJin\":3.5}").getStatus()).isEqualTo(200);
    }
}
