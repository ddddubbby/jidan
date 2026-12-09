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
import com.egg.chanjet.ChanjetClients;
import com.egg.chanjet.FakeChanjetClient;
import com.egg.common.CurrentUser;
import com.egg.common.Role;
import com.egg.pricing.PricingService;
import com.egg.pricing.PricingService.Result;
import com.egg.pricing.RoundMode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 系统设置 push.doc-type：审核时按它组装采购入库单或进货单的报文，并记在单上；回传与重新回传照单上记的类型发，
 * 审核后再改设置不影响这张单；退回待审核清掉类型。只在模拟好生意上验证，未经真实账套验证。
 */
class PushDocTypeTest {

    PurchaseOrderMapper orders = mock(PurchaseOrderMapper.class);
    WeighRecordMapper records = mock(WeighRecordMapper.class);
    PricingService pricing = mock(PricingService.class);
    OptionService options = mock(OptionService.class);
    ArchiveService archive = mock(ArchiveService.class);
    FakeChanjetClient chanjet = new FakeChanjetClient(null);
    ChanjetClients clients = mock(ChanjetClients.class);
    ObjectMapper json = new ObjectMapper();
    OrderFlowService flow = new OrderFlowService(orders, records, pricing, options, archive, clients, json,
            new TransactionTemplate(mock(PlatformTransactionManager.class)));
    CurrentUser me = new CurrentUser(1, "管理员", "13800000000", Role.ADMIN, 1);
    PurchaseOrder order;

    @BeforeEach
    void setUp() {
        when(clients.current()).thenReturn(chanjet);
        order = new PurchaseOrder();
        order.id = 7L;
        order.code = "CGRK-20261203-001";
        order.batchNo = "SG20261203-1";
        order.status = OrderStatus.PENDING;
        order.bizDate = LocalDate.of(2026, 12, 3);
        order.ruleId = 1L;
        order.specId = 1L;
        order.productId = 1L;
        order.vendorId = 1L;
        order.warehouseId = 1L;
        when(orders.selectOne(any())).thenAnswer(i -> order);

        WeighRecord r = new WeighRecord();
        r.netJin = new BigDecimal("46.5");
        when(records.selectList(any())).thenReturn(List.of(r));
        when(pricing.price(any())).thenReturn(new Result(1, new BigDecimal("46.5"), new BigDecimal("46.5"),
                BigDecimal.ZERO, new BigDecimal("47"), new BigDecimal("45"), new BigDecimal("150"), null, 1L, "标准",
                BigDecimal.ONE, new BigDecimal("2"), BigDecimal.TEN, new BigDecimal("160"), new BigDecimal("160"),
                RoundMode.HALF, List.of()));

        Product p = new Product();
        p.hsCode = "SP0001";
        p.unitName = "斤"; // 好生意里粉蛋的主计量单位是斤，回传仍要按箱
        Vendor v = new Vendor();
        v.hsCode = "GYS0001";
        Warehouse w = new Warehouse();
        w.hsCode = "CK01";
        when(archive.product(1L)).thenReturn(p);
        when(archive.vendor(1L)).thenReturn(v);
        when(archive.warehouse(1L)).thenReturn(w);

        for (String k : List.of("push.remark", "push.remark-max-length", "invoice.type", "invoice.tax-rate",
                "push.on-approve", "push.doc-type", "push.lot-no")) {
            when(options.get(k)).thenReturn(Options.find(k).defaultValue());
        }
    }

    @Test
    void defaultIsPurchaseStockInAsBefore() {
        assertThat(Options.find("push.doc-type").defaultValue()).isEqualTo("stockin");

        OrderFlowService.Flow f = flow.approve(7, me);

        assertThat(f.status()).isEqualTo(OrderStatus.PUSHED);
        assertThat(f.hsId()).startsWith("FAKE-").doesNotStartWith("FAKE-JHD-");
        assertThat(order.pushDoc).isEqualTo("stockin");
        assertThat(order.pushPayload).contains("\"detailList\"").doesNotContain("goodsItems")
                .contains("\"transUomName\":\"箱\"");
    }

    @Test
    void goodsReceiptSettingPushesGoodsReceipt() throws Exception {
        when(options.get("push.doc-type")).thenReturn("goods-receipt");

        OrderFlowService.Flow f = flow.approve(7, me);

        assertThat(f.status()).isEqualTo(OrderStatus.PUSHED);
        assertThat(f.hsId()).startsWith("FAKE-JHD-");
        assertThat(order.pushDoc).isEqualTo("goods-receipt");
        JsonNode sent = json.readTree(chanjet.sentPayloads().get(0));
        assertThat(sent.has("detailList")).isFalse();
        JsonNode line = sent.get("goodsItems").get(0);
        assertThat(line.get("isFreeGift").asInt()).isZero();
        assertThat(line.get("amount").decimalValue()).isEqualByComparingTo("160");
        assertThat(line.get("productCode").asText()).isEqualTo("SP0001");
        assertThat(line.get("inventoryLotNo").asText()).isEqualTo("SG20261203-1");
        assertThat(line.get("transQty").asInt()).isEqualTo(1);
        assertThat(line.get("transUomName").asText()).isEqualTo("箱");
        assertThat(line.get("price").decimalValue()).isEqualByComparingTo("160");
        assertThat(line.get("trans2Qty").decimalValue()).isEqualByComparingTo("46.5");
        assertThat(line.get("trans2UomName").asText()).isEqualTo("斤");
    }

    @Test
    void repushUsesTypeFrozenAtApprovalEvenIfSettingChanged() {
        when(options.get("push.on-approve")).thenReturn("manual");
        when(options.get("push.doc-type")).thenReturn("goods-receipt");
        flow.approve(7, me);
        assertThat(order.status).isEqualTo(OrderStatus.APPROVED);

        when(options.get("push.doc-type")).thenReturn("stockin");
        OrderFlowService.Flow f = flow.push(7, me);

        assertThat(f.hsId()).startsWith("FAKE-JHD-");
    }

    @Test
    void ordersApprovedBeforeTheSettingExistedStillPushAsStockIn() {
        when(options.get("push.on-approve")).thenReturn("manual");
        flow.approve(7, me);
        order.pushDoc = null; // 改版前审核的单

        assertThat(flow.push(7, me).hsId()).doesNotStartWith("FAKE-JHD-");
    }

    @Test
    void unapproveClearsTheType() {
        when(options.get("push.on-approve")).thenReturn("manual");
        when(options.get("push.doc-type")).thenReturn("goods-receipt");
        flow.approve(7, me);

        flow.unapprove(7, me);

        assertThat(order.pushDoc).isNull();
        assertThat(order.pushPayload).isNull();
    }
}
