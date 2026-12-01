package com.egg.basics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.egg.basics.BasePriceService.Item;
import com.egg.common.ApiException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 保存基准价就是“基准价变动”：这一天这个规格所有规则单独改过的行情价复位，响应里写明刷新到几条、复位了几条。 */
class BasePriceResetTest {

    static final long SPEC = 2;
    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    BasePriceMapper mapper = mock(BasePriceMapper.class);
    SpecService specs = mock(SpecService.class);
    BasePriceService service = new BasePriceService(mapper, specs);

    @BeforeEach
    void setUp() {
        Spec spec = new Spec();
        spec.id = SPEC;
        spec.name = "360枚/箱";
        spec.stdNetJin = new BigDecimal("90");
        when(specs.get(SPEC)).thenReturn(spec);
        when(specs.listEnabled()).thenReturn(List.of(spec));
        BasePrice yesterday = new BasePrice();
        yesterday.priceDate = TODAY.minusDays(1);
        yesterday.specId = SPEC;
        yesterday.basePrice = new BigDecimal("178");
        when(mapper.selectList(any())).thenReturn(List.of(yesterday));
    }

    @Test
    void savingResetsThatDayAndSpecAndReportsCounts() {
        when(mapper.resetRules(TODAY, SPEC)).thenReturn(1);
        when(mapper.countRules(SPEC)).thenReturn(5);

        Item item = service.save(TODAY, SPEC, new BigDecimal("180"), 9L);

        verify(mapper).upsert(any(), anyLong(), any(), any(), any());
        verify(mapper).resetRules(TODAY, SPEC);
        assertThat(item.price()).isEqualByComparingTo("180");
        assertThat(item.prevPrice()).isEqualByComparingTo("178");
        assertThat(item.ruleCount()).isEqualTo(5);
        assertThat(item.resetCount()).isEqualTo(1);
    }

    @Test
    void readingADayCarriesNoCounts() {
        Item item = service.day(TODAY).items().get(0);

        assertThat(item.ruleCount()).isNull();
        assertThat(item.resetCount()).isNull();
        verify(mapper, never()).resetRules(any(), anyLong());
    }

    @Test
    void unknownSpecSavesNothing() {
        when(specs.get(99)).thenThrow(ApiException.invalid("规格不存在"));

        assertThatThrownBy(() -> service.save(TODAY, 99, new BigDecimal("180"), 9L)).isInstanceOf(ApiException.class);
        verify(mapper, never()).upsert(any(), anyLong(), any(), any(), any());
        verify(mapper, never()).resetRules(any(), anyLong());
    }
}
