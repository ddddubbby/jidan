package com.egg.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.egg.basics.BasePrice;
import com.egg.basics.BasePriceMapper;
import com.egg.basics.OptionService;
import com.egg.basics.Spec;
import com.egg.basics.SpecService;
import com.egg.basics.TareBoxMapper;
import com.egg.pricing.PricingService.Request;
import com.egg.pricing.PricingService.Result;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * 规则单独改的行情价只算在改价时规则所属的那个规格上（0.2.2-1.2 第 2 轮，PR #110 评审对手 A、C 的复现）。
 * 规则后来改了规格：另一个规格的单子不能用这个价，原来那个规格的单子照旧用到那个规格的基准价保存为止。
 * <p>
 * 今日基准价：240 枚/箱 120 元（标准 60 斤）。360 枚/箱的单子是 v7 第 6 章李四的 10 箱：均重 92 斤、标准 90 斤、
 * 系数 0.5，价差 +1 元/箱。
 */
class RulePriceSpecTest {

    static final long RULE = 1;
    static final long SPEC_240 = 1;
    static final long SPEC_360 = 2;
    static final LocalDate TODAY = LocalDate.now();
    static final List<BigDecimal> LI_SI = Stream.of("93", "91.6", "92", "92", "92", "91.2", "91.2", "91.2", "91.2", "95.6")
            .map(BigDecimal::new).toList();
    static final List<BigDecimal> EIGHT_STD_240 = Collections.nCopies(8, new BigDecimal("60"));

    PricingRule rule = new PricingRule();
    InMemoryRulePrices rulePrices = new InMemoryRulePrices();
    BasePriceMapper basePrices = mock(BasePriceMapper.class);
    RuleService rules;
    PricingService pricing;

    @BeforeEach
    void setUp() {
        rule.id = RULE;
        rule.name = "粉蛋李四收购定价方案";
        rule.kind = "BUY";
        rule.productId = 7L;
        rule.specId = SPEC_360;
        rule.lossJin = BigDecimal.ZERO;
        rule.coef = new BigDecimal("0.5");
        rule.enabled = true;
        PricingRuleMapper ruleMapper = mock(PricingRuleMapper.class);
        when(ruleMapper.selectById(RULE)).thenReturn(rule);

        Spec s240 = spec(SPEC_240, "240枚/箱", "60");
        Spec s360 = spec(SPEC_360, "360枚/箱", "90");
        SpecService specs = mock(SpecService.class);
        when(specs.get(SPEC_240)).thenReturn(s240);
        when(specs.get(SPEC_360)).thenReturn(s360);
        when(specs.list()).thenReturn(List.of(s240, s360));

        BasePrice base240 = new BasePrice();
        base240.priceDate = TODAY;
        base240.specId = SPEC_240;
        base240.basePrice = new BigDecimal("120");
        when(basePrices.selectOne(any())).thenReturn(base240);
        when(basePrices.selectList(any())).thenReturn(List.of(base240));

        OptionService options = mock(OptionService.class);
        when(options.get("round.mode")).thenReturn("half");
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(ResultSetExtractor.class)))
                .thenReturn(Map.of(7L, "粉蛋"));

        rules = new RuleService(ruleMapper, specs, mock(TareBoxMapper.class), basePrices, rulePrices, jdbc);
        pricing = new PricingService(specs, basePrices, options, ruleMapper, rulePrices);
    }

    static Spec spec(long id, String name, String stdNetJin) {
        Spec s = new Spec();
        s.id = id;
        s.name = name;
        s.stdNetJin = new BigDecimal(stdNetJin);
        s.enabled = true;
        return s;
    }

    /** 对手 A：规则 1 是 360 枚/箱时单独改 200，然后改成 240 枚/箱。 */
    @Test
    void ownPriceSetFor360DoesNotFollowTheRuleTo240() {
        rules.setPrice(RULE, TODAY, new BigDecimal("200"), 9L);
        rule.specId = SPEC_240;

        Result quote240 = pricing.price(new Request(RULE, SPEC_240, TODAY, List.of(new BigDecimal("60"))));
        assertThat(quote240.basePrice()).isEqualByComparingTo("120");
        assertThat(quote240.unitPrice()).isEqualByComparingTo("120");

        assertThat(rules.get(RULE).ownPrice()).isNull();
    }

    /** 360 的待审核单在规则改规格之前就选了这条规则，它仍按为 360 改的价算，直到 360 的基准价保存时复位。 */
    @Test
    void the360OrderKeepsTheOwnPriceSetFor360() {
        rules.setPrice(RULE, TODAY, new BigDecimal("200"), 9L);
        rule.specId = SPEC_240;

        Result order360 = pricing.price(new Request(RULE, SPEC_360, TODAY, LI_SI));

        assertThat(order360.basePrice()).isEqualByComparingTo("200");
        assertThat(order360.unitPrice()).isEqualByComparingTo("201");
        assertThat(order360.amount()).isEqualByComparingTo("2010");
    }

    /** 对手 C：规则 5 原是 240 枚/箱（240 的单 2 用它），改成 360 枚/箱后单独改 185；单 2 仍按 240 当日的价算。 */
    @Test
    void ownPriceSetAfterMovingTo360DoesNotPriceThe240Order() {
        rule.specId = SPEC_360; // 原是 240，管理员改成了 360
        rules.setPrice(RULE, TODAY, new BigDecimal("185"), 9L);

        Result order240 = pricing.price(new Request(RULE, SPEC_240, TODAY, EIGHT_STD_240));

        assertThat(order240.basePrice()).isEqualByComparingTo("120");
        assertThat(order240.unitPrice()).isEqualByComparingTo("120");
        assertThat(order240.amount()).isEqualByComparingTo("960");
        assertThat(rules.get(RULE).ownPrice()).isEqualByComparingTo("185");
    }

    /**
     * 第 3 轮，对手 B：规则 360 时单独改 190，改到 240 后，抽屉换回 360 时写“跟随基准价”，不填保存却按 190 计价。
     * 抽屉只能从规则视图得知规则今日在别的规格上留着的价，所以规则视图要按规格把它们都给出来。看的是接口返回的 JSON。
     */
    @Test
    void ruleViewListsTodaysOwnPricesOnEverySpec() {
        rules.setPrice(RULE, TODAY, new BigDecimal("190"), 9L);
        rule.specId = SPEC_240;

        JsonNode moved = new ObjectMapper().valueToTree(rules.get(RULE));
        assertThat(moved.path("ownPrice").isNull()).isTrue();
        assertThat(moved.path("ownPriceBySpec").path(String.valueOf(SPEC_360)).decimalValue()).isEqualByComparingTo("190");
        assertThat(moved.path("ownPriceBySpec").has(String.valueOf(SPEC_240))).isFalse();

        rules.setPrice(RULE, TODAY, new BigDecimal("125"), 9L);

        JsonNode both = new ObjectMapper().valueToTree(rules.get(RULE));
        assertThat(both.path("ownPrice").decimalValue()).isEqualByComparingTo("125");
        assertThat(both.path("ownPriceBySpec").path(String.valueOf(SPEC_240)).decimalValue()).isEqualByComparingTo("125");
        assertThat(both.path("ownPriceBySpec").path(String.valueOf(SPEC_360)).decimalValue()).isEqualByComparingTo("190");
    }

    /** rule_price 表的替身：按主键存取，不含业务判断。 */
    static class InMemoryRulePrices implements RulePriceMapper {
        final Map<String, RulePrice> rows = new HashMap<>();

        static String key(long ruleId, long specId, LocalDate date) {
            return ruleId + "#" + specId + "#" + date;
        }

        @Override
        public void upsert(long ruleId, long specId, LocalDate date, BigDecimal price, Long by, LocalDateTime at) {
            RulePrice p = new RulePrice();
            p.ruleId = ruleId;
            p.specId = specId;
            p.priceDate = date;
            p.price = price;
            p.updatedBy = by;
            p.updatedAt = at;
            rows.put(key(ruleId, specId, date), p);
        }

        @Override
        public void delete(long ruleId, long specId, LocalDate date) {
            rows.remove(key(ruleId, specId, date));
        }

        @Override
        public BigDecimal price(long ruleId, long specId, LocalDate date) {
            RulePrice p = rows.get(key(ruleId, specId, date));
            return p == null ? null : p.price;
        }

        @Override
        public List<RulePrice> onDate(LocalDate date) {
            return rows.values().stream().filter(p -> p.priceDate.equals(date)).toList();
        }
    }
}
