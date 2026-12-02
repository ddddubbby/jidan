package com.egg.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import com.egg.basics.BasePrice;
import com.egg.basics.BasePriceMapper;
import com.egg.basics.OptionService;
import com.egg.basics.Spec;
import com.egg.basics.SpecService;
import com.egg.pricing.PricingService.PriceSource;
import com.egg.pricing.PricingService.Request;
import com.egg.pricing.PricingService.Result;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 计价取行情价的顺序（0.2.2-1.2）：规则当日单独改过的价优先，没有再用当日同规格的基准价。
 * 箱子是 v7 第 6 章李四的 10 箱：均重 92 斤、标准 90 斤、系数 0.5，价差 +1 元/箱。
 */
class PricingServiceMarketPriceTest {

    static final long SPEC = 2;
    static final long RULE = 1;
    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    static final List<BigDecimal> LI_SI = Stream.of("93", "91.6", "92", "92", "92", "91.2", "91.2", "91.2", "91.2", "95.6")
            .map(BigDecimal::new).toList();

    BasePriceMapper basePrices = mock(BasePriceMapper.class);
    RulePriceMapper rulePrices = mock(RulePriceMapper.class);
    PricingService pricing;

    @BeforeEach
    void setUp() {
        SpecService specs = mock(SpecService.class);
        Spec spec = new Spec();
        spec.id = SPEC;
        spec.stdNetJin = new BigDecimal("90");
        when(specs.get(SPEC)).thenReturn(spec);

        OptionService options = mock(OptionService.class);
        when(options.get("round.mode")).thenReturn("half");

        PricingRuleMapper rules = mock(PricingRuleMapper.class);
        PricingRule rule = new PricingRule();
        rule.id = RULE;
        rule.name = "粉蛋李四收购定价方案";
        rule.specId = SPEC;
        rule.coef = new BigDecimal("0.5");
        rule.lossJin = BigDecimal.ZERO;
        when(rules.selectById(RULE)).thenReturn(rule);

        pricing = new PricingService(specs, basePrices, options, rules, rulePrices);
    }

    void basePrice(String price) {
        BasePrice bp = new BasePrice();
        bp.priceDate = TODAY;
        bp.specId = SPEC;
        bp.basePrice = new BigDecimal(price);
        when(basePrices.selectOne(any())).thenReturn(bp);
    }

    Result price(Long ruleId, LocalDate date) {
        return pricing.price(new Request(ruleId, SPEC, date, LI_SI));
    }

    @Test
    void ruleOwnPriceWinsOverBasePrice() {
        basePrice("180");
        when(rulePrices.price(RULE, SPEC, TODAY)).thenReturn(new BigDecimal("170"));

        Result r = price(RULE, TODAY);

        assertThat(r.basePrice()).isEqualByComparingTo("170");
        assertThat(r.basePriceSource()).isEqualTo(PriceSource.RULE);
        assertThat(r.unitPrice()).isEqualByComparingTo("171");
        assertThat(r.amount()).isEqualByComparingTo("1710");
        assertThat(r.issues()).isEmpty();
    }

    @Test
    void ruleWithoutOwnPriceFollowsBasePrice() {
        basePrice("180");

        Result r = price(RULE, TODAY);

        assertThat(r.basePrice()).isEqualByComparingTo("180");
        assertThat(r.basePriceSource()).isEqualTo(PriceSource.BASE);
        assertThat(r.unitPrice()).isEqualByComparingTo("181");
        assertThat(r.amount()).isEqualByComparingTo("1810");
    }

    @Test
    void ownPriceOfAnotherDayDoesNotApply() {
        basePrice("182");
        when(rulePrices.price(RULE, SPEC, TODAY)).thenReturn(new BigDecimal("170"));

        Result r = price(RULE, TODAY.plusDays(1));

        assertThat(r.unitPrice()).isEqualByComparingTo("183");
    }

    @Test
    void ownPriceAloneIsEnoughWithoutBasePrice() {
        when(rulePrices.price(RULE, SPEC, TODAY)).thenReturn(new BigDecimal("165"));

        Result r = price(RULE, TODAY);

        assertThat(r.unitPrice()).isEqualByComparingTo("166");
        assertThat(r.issues()).isEmpty();
    }

    @Test
    void neitherOwnNorBasePriceIsMissingBasePrice() {
        Result r = price(RULE, TODAY);

        assertThat(r.basePrice()).isNull();
        assertThat(r.basePriceSource()).isNull();
        assertThat(r.unitPrice()).isNull();
        assertThat(r.amount()).isNull();
        assertThat(r.issues()).containsExactly(PricingService.NO_BASE_PRICE);
    }

    @Test
    void orderWithoutRuleStillShowsBasePrice() {
        basePrice("180");

        Result r = price(null, TODAY);

        assertThat(r.basePrice()).isEqualByComparingTo("180");
        assertThat(r.unitPrice()).isNull();
        assertThat(r.issues()).containsExactly(PricingService.NO_RULE);
    }

    /** 审核后的单据按冻结值还原：单据上没记 M0 是基准价还是规则行情价，不冒充任何一种。 */
    @Test
    void frozenValuesCarryNoSource() {
        Result r = PricingService.compute(LI_SI, new BigDecimal("90"), new BigDecimal("172"), RULE, "粉蛋李四收购定价方案",
                new BigDecimal("0.5"), BigDecimal.ZERO, RoundMode.HALF);

        assertThat(r.unitPrice()).isEqualByComparingTo("173");
        assertThat(r.basePriceSource()).isNull();
    }
}
