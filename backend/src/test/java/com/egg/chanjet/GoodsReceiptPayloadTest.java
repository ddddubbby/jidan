package com.egg.chanjet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

/** 进货单报文照开放平台文档“进货单新增”组装；模拟好生意按该文档必填项检查。未经真实账套验证。 */
class GoodsReceiptPayloadTest {

    ObjectMapper json = new ObjectMapper();
    StockInPayload.Input in = new StockInPayload.Input(LocalDate.of(2026, 12, 3), "CGRK-20261203-001", "GENERAL",
            "GYS0001", "CK01", "共 2 箱", "SP0001", 2, "箱", new BigDecimal("160"), new BigDecimal("13"),
            new BigDecimal("320"), "SG20261203-1", new BigDecimal("89.76"));

    @Test
    void headAndGoodsItemsFollowTheDoc() throws Exception {
        JsonNode root = json.readTree(StockInPayload.buildGoodsReceipt(json, in));

        assertThat(root.get("bizDate").asText()).isEqualTo("2026-12-03");
        assertThat(root.get("code").asText()).isEqualTo("CGRK-20261203-001");
        assertThat(root.get("redBlueFlagEnum").asText()).isEqualTo("BLUE");
        assertThat(root.get("noteTypeEnum").asText()).isEqualTo("NORMORL_INVOICE");
        assertThat(root.get("custVendorCode").asText()).isEqualTo("GYS0001");
        assertThat(root.get("comments").asText()).isEqualTo("共 2 箱");
        assertThat(root.has("detailList")).isFalse();
        JsonNode line = root.get("goodsItems").get(0);
        assertThat(line.get("productCode").asText()).isEqualTo("SP0001");
        assertThat(line.get("warehouseCode").asText()).isEqualTo("CK01");
        assertThat(line.get("isFreeGift").isNumber()).isTrue();
        assertThat(line.get("isFreeGift").asInt()).isZero();
        assertThat(line.get("transQty").asInt()).isEqualTo(2);
        assertThat(line.get("transUomName").asText()).isEqualTo("箱");
        assertThat(line.get("price").decimalValue()).isEqualByComparingTo("160");
        assertThat(line.get("taxPct").decimalValue()).isEqualByComparingTo("13");
        assertThat(line.get("amount").decimalValue()).isEqualByComparingTo("320");
        assertThat(line.get("inventoryLotNo").asText()).isEqualTo("SG20261203-1");
        assertThat(line.get("trans2Qty").decimalValue()).isEqualByComparingTo("89.76");
        assertThat(line.get("trans2UomName").asText()).isEqualTo("斤");
    }

    @Test
    void stockInCarriesLotNoToo() throws Exception {
        JsonNode line = json.readTree(StockInPayload.build(json, in)).get("detailList").get(0);
        assertThat(line.get("inventoryLotNo").asText()).isEqualTo("SG20261203-1");
        assertThat(line.has("trans2Qty")).isFalse();
    }

    @Test
    void lotNoOmittedWhenOff() throws Exception {
        StockInPayload.Input off = new StockInPayload.Input(in.bizDate(), in.code(), in.noteType(), in.vendorCode(),
                in.warehouseCode(), in.comments(), in.productCode(), in.boxCount(), in.unitName(), in.price(),
                in.taxPct(), in.amount(), null, in.netJin());
        assertThat(json.readTree(StockInPayload.build(json, off)).get("detailList").get(0).has("inventoryLotNo")).isFalse();
        assertThat(json.readTree(StockInPayload.buildGoodsReceipt(json, off)).get("goodsItems").get(0).has("inventoryLotNo"))
                .isFalse();
    }

    @Test
    void fakeAcceptsGoodsReceiptAndRejectsStockInPayloadSentAsGoodsReceipt() {
        FakeChanjetClient fake = new FakeChanjetClient(null);

        assertThat(fake.addGoodsReceipt(StockInPayload.buildGoodsReceipt(json, in))).startsWith("FAKE-JHD-");
        assertThatThrownBy(() -> fake.addGoodsReceipt(StockInPayload.build(json, in)))
                .isInstanceOf(ChanjetException.Rejected.class).hasMessageContaining("进货单新增")
                .hasMessageContaining("goodsItems");
        assertThatThrownBy(() -> fake.addPurchaseStockIn(StockInPayload.buildGoodsReceipt(json, in)))
                .isInstanceOf(ChanjetException.Rejected.class).hasMessageContaining("detailList");
    }
}
