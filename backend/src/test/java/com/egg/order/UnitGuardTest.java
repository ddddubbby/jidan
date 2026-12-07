package com.egg.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.egg.archive.ArchiveService;
import com.egg.archive.Product;
import com.egg.archive.Vendor;
import com.egg.archive.Warehouse;
import com.egg.basics.OptionService;
import com.egg.basics.Options;
import com.egg.chanjet.FakeChanjetClient;
import com.egg.common.CurrentUser;
import com.egg.common.Role;
import com.egg.pricing.PricingService;
import com.egg.pricing.PricingService.Result;
import com.egg.pricing.RoundMode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PUSH-3 回归：账套里商品主计量单位是“斤”（真实账套的情形）时，6 箱绝不能作为“6 斤”发出去。
 * 1. 发出前检查报文：单位必须是箱、数量是箱数，进货单数量2是总净重斤数；不合格不发，单据上写明原因。
 * 2. 进货单回传后读回核对；好生意若把数量当成斤再自己折算（模拟），单据上标出不符。
 */
class UnitGuardTest {

    PurchaseOrderMapper orders = mock(PurchaseOrderMapper.class);
    WeighRecordMapper records = mock(WeighRecordMapper.class);
    PricingService pricing = mock(PricingService.class);
    OptionService options = mock(OptionService.class);
    ArchiveService archive = mock(ArchiveService.class);
    FakeChanjetClient chanjet = new FakeChanjetClient();
    ObjectMapper json = new ObjectMapper();
    OrderFlowService flow = new OrderFlowService(orders, records, pricing, options, archive, chanjet, json,
            new TransactionTemplate(mock(PlatformTransactionManager.class)));
    CurrentUser me = new CurrentUser(1, "管理员", "13800000000", Role.ADMIN);
    PurchaseOrder order;

    /** 6 箱，逐箱 14.96 斤，共 89.76 斤；155 元/箱，共 930 元（照真实账套那张单）。 */
    @BeforeEach
    void setUp() {
        order = new PurchaseOrder();
        order.id = 7L;
        order.code = "CGRK20261203002";
        order.batchNo = "SG20261203-2";
        order.status = OrderStatus.PENDING;
        order.bizDate = LocalDate.of(2026, 12, 3);
        order.ruleId = 1L;
        order.specId = 1L;
        order.productId = 1L;
        order.vendorId = 1L;
        order.warehouseId = 1L;
        when(orders.selectOne(any())).thenAnswer(i -> order);
        List<WeighRecord> recs = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            WeighRecord r = new WeighRecord();
            r.netJin = new BigDecimal("14.96");
            recs.add(r);
        }
        when(records.selectList(any())).thenReturn(recs);
        when(pricing.price(any())).thenReturn(new Result(6, new BigDecimal("89.76"), new BigDecimal("14.96"),
                BigDecimal.ZERO, new BigDecimal("15"), new BigDecimal("15"), new BigDecimal("155"), null, 1L, "湘源配置",
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("155"), new BigDecimal("930"),
                RoundMode.HALF, List.of()));
        Product p = new Product();
        p.hsCode = "0001";
        p.unitName = "斤"; // 真实账套：粉蛋主计量单位是斤，箱是辅助单位
        Vendor v = new Vendor();
        v.hsCode = "0004";
        Warehouse w = new Warehouse();
        w.hsCode = "001";
        when(archive.product(1L)).thenReturn(p);
        when(archive.vendor(1L)).thenReturn(v);
        when(archive.warehouse(1L)).thenReturn(w);
        for (Options.Def d : Options.of(Options.Group.values())) {
            when(options.get(d.key())).thenReturn(d.defaultValue());
        }
        when(options.get("push.doc-type")).thenReturn("goods-receipt");
    }

    @Test
    void goodsReceiptGoesOutAsSixBoxesAndReadBackMatches() {
        OrderFlowService.Flow f = flow.approve(7, me);

        assertThat(f.status()).isEqualTo(OrderStatus.PUSHED);
        assertThat(f.pushError()).isNull();
        assertThat(chanjet.sentPayloads()).singleElement().asString()
                .contains("\"transQty\":6,\"transUomName\":\"箱\",\"trans2Qty\":89.76,\"trans2UomName\":\"斤\"")
                .doesNotContain("\"transUomName\":\"斤\"");
    }

    @Test
    void stockInGoesOutAsSixBoxes() {
        when(options.get("push.doc-type")).thenReturn("stockin");

        assertThat(flow.approve(7, me).status()).isEqualTo(OrderStatus.PUSHED);
        assertThat(chanjet.sentPayloads()).singleElement().asString()
                .contains("\"transQty\":6,\"transUomName\":\"箱\"").doesNotContain("斤\",");
    }

    @Test
    void oldPayloadInJinIsNotSentAgain() {
        when(options.get("push.on-approve")).thenReturn("manual");
        flow.approve(7, me);
        // 旧版本审核时存下的报文：单位取了商品主单位“斤”，没有数量2
        order.pushPayload = order.pushPayload.replace("\"transUomName\":\"箱\"", "\"transUomName\":\"斤\"")
                .replace(",\"trans2Qty\":89.76,\"trans2UomName\":\"斤\"", "");

        OrderFlowService.Flow f = flow.push(7, me);

        assertThat(chanjet.sentPayloads()).isEmpty();
        assertThat(f.status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(f.pushError()).startsWith("报文检查没通过，没有发给好生意").contains("单位是“斤”，应为“箱”")
                .contains("数量2 是 空，应为本单总净重 89.76 斤").contains("退回待审核再审核");
    }

    @Test
    void unapproveAndApproveAgainFixesIt() {
        when(options.get("push.on-approve")).thenReturn("manual");
        flow.approve(7, me);
        order.pushPayload = order.pushPayload.replace("\"transUomName\":\"箱\"", "\"transUomName\":\"斤\"");
        flow.push(7, me);
        flow.unapprove(7, me);
        when(options.get("push.on-approve")).thenReturn("auto");

        OrderFlowService.Flow f = flow.approve(7, me);

        assertThat(f.status()).isEqualTo(OrderStatus.PUSHED);
        assertThat(f.pushError()).isNull();
        assertThat(chanjet.sentPayloads()).singleElement().asString().contains("\"transUomName\":\"箱\"");
    }

    @Test
    void readBackFlagsWhenChanjetConvertsSixBoxesIntoJin() {
        chanjet.convertsUnits(true);

        OrderFlowService.Flow f = flow.approve(7, me);

        assertThat(f.status()).isEqualTo(OrderStatus.PUSHED);
        assertThat(f.pushError()).contains("数量与本单不符").contains("好生意记的是 6 斤、数量2 0.13 箱")
                .contains("本单是 6 箱、89.76 斤");
    }
}
