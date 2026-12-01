package com.egg.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.egg.basics.BasePrice;
import com.egg.basics.BasePriceMapper;
import com.egg.basics.Spec;
import com.egg.basics.SpecService;
import com.egg.basics.TareBoxMapper;
import com.egg.common.ApiException;
import com.egg.pricing.RuleService.RuleDayPrice;
import com.egg.pricing.RuleService.RuleView;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** 规则单独改行情价、改回跟随基准价，规则视图里带今日的基准价与单独改的价（0.2.2-1.2）。 */
class RuleMarketPriceTest {

    static final long RULE = 1;
    static final long SPEC = 2;
    static final LocalDate TODAY = LocalDate.now();

    PricingRuleMapper rules = mock(PricingRuleMapper.class);
    BasePriceMapper basePrices = mock(BasePriceMapper.class);
    RulePriceMapper rulePrices = mock(RulePriceMapper.class);
    SpecService specs = mock(SpecService.class);
    NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    RuleService service = new RuleService(rules, specs, mock(TareBoxMapper.class), basePrices, rulePrices, jdbc);

    @BeforeEach
    void setUp() {
        PricingRule r = new PricingRule();
        r.id = RULE;
        r.name = "粉蛋李四收购定价方案";
        r.kind = "BUY";
        r.productId = 7L;
        r.specId = SPEC;
        r.lossJin = BigDecimal.ZERO;
        r.coef = new BigDecimal("0.5");
        r.enabled = true;
        when(rules.selectById(RULE)).thenReturn(r);

        BasePrice bp = new BasePrice();
        bp.priceDate = TODAY;
        bp.specId = SPEC;
        bp.basePrice = new BigDecimal("178");
        when(basePrices.selectOne(any())).thenReturn(bp);
        when(basePrices.selectList(any())).thenReturn(List.of(bp));

        Spec spec = new Spec();
        spec.id = SPEC;
        spec.name = "360枚/箱";
        spec.stdNetJin = new BigDecimal("90");
        when(specs.list()).thenReturn(List.of(spec));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(ResultSetExtractor.class)))
                .thenReturn(Map.of(7L, "粉蛋"));
    }

    @Test
    void settingAnOwnPriceStoresItForThatDay() {
        RuleDayPrice p = service.setPrice(RULE, TODAY, new BigDecimal("170"), 9L);

        verify(rulePrices).upsert(eq(RULE), eq(SPEC), eq(TODAY), eq(new BigDecimal("170")), eq(9L), any());
        assertThat(p.ownPrice()).isEqualByComparingTo("170");
        assertThat(p.basePrice()).isEqualByComparingTo("178");
    }

    @Test
    void clearingTheOwnPriceFollowsBasePriceAgain() {
        RuleDayPrice p = service.setPrice(RULE, TODAY, null, 9L);

        verify(rulePrices).delete(RULE, SPEC, TODAY);
        verify(rulePrices, never()).upsert(anyLong(), anyLong(), any(), any(), any(), any());
        assertThat(p.ownPrice()).isNull();
        assertThat(p.basePrice()).isEqualByComparingTo("178");
    }

    @Test
    void unknownRuleIsRejected() {
        assertThatThrownBy(() -> service.setPrice(99, TODAY, new BigDecimal("170"), 9L)).isInstanceOf(ApiException.class);
        verify(rulePrices, never()).upsert(anyLong(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void ruleViewCarriesTodaysBaseAndOwnPrice() {
        RulePrice own = new RulePrice();
        own.ruleId = RULE;
        own.specId = SPEC;
        own.priceDate = TODAY;
        own.price = new BigDecimal("170");
        when(rulePrices.onDate(TODAY)).thenReturn(List.of(own));

        RuleView v = service.get(RULE);

        assertThat(v.basePrice()).isEqualByComparingTo("178");
        assertThat(v.ownPrice()).isEqualByComparingTo("170");
    }

    @Test
    void ruleViewWithoutOwnPriceHasOnlyBasePrice() {
        RuleView v = service.get(RULE);

        assertThat(v.basePrice()).isEqualByComparingTo("178");
        assertThat(v.ownPrice()).isNull();
    }
}
