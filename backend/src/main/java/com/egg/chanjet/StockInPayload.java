package com.egg.chanjet;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 采购入库单报文：全系统唯一组装的地方，只在审核时组装一次，原文存进 {@code push_payload}，
 * 之后的重新回传原样再发（开发规格 3.4、3.5）。字段映射照 v7 7.1，并已逐项对照开放平台文档“采购入库单新增”
 * （/docs/file/apiFile/zplus/zjkcgl/30644?id=32738）：表头 {@code bizDate}、{@code code}、{@code redBlueFlagEnum}、
 * {@code noteTypeEnum}、{@code custVendorCode}、{@code warehouseCode} 与明细 {@code productCode}、{@code warehouseCode}、
 * {@code taxPct}、{@code transQty}、{@code transUomName}、{@code price} 是文档里的必填项，全部带上；{@code comments}、{@code amount} 选填。
 * <p>
 * {@code bookid}：文档的请求体表格里也列了它，但请求示例里没有，其余接口都把它列为路径参数；这里照 v7 7.1 只放在路径上。
 * <p>
 * 开票类型：系统设置 {@code invoice.type} 存的是 {@code NO_INVOICE / GENERAL / SPECIAL}，组装时换成文档的枚举值
 * {@code NO_INVOICE / NORMORL_INVOICE / SPECIAL_INVOICE}（{@code NORMORL} 是文档原文的拼法，照抄）。
 * <p>
 * 进货单：系统设置 {@code push.doc-type = goods-receipt} 时改用 {@link #buildGoodsReceipt}，对照开放平台文档“进货单新增”
 * （/docs/file/apiFile/zplus/zjcggl/jhd?id=31855）：表头必填 {@code bizDate}、{@code code}、{@code redBlueFlagEnum}、
 * {@code noteTypeEnum}、{@code custVendorCode} 与 {@code goodsItems}；明细必填 {@code productCode}、{@code warehouseCode}、
 * {@code isFreeGift}、{@code transQty}、{@code transUomName}、{@code price}、{@code amount}。表头仓库、税率、备注选填，照采购入库单一样带上。
 * {@code isFreeGift} 文档表格写 string，示例写数字 0，这里照示例发 0（不是赠品）。
 * <p>
 * 双单位（业务方 2026-12-07 定）：进货单同时上报箱和斤，不让好生意自己换算。数量 {@code transQty} = 箱数、
 * {@code transUomName} = “箱”、单价 {@code price} 按箱；数量2 {@code trans2Qty} = 实际总净重、{@code trans2UomName} = “斤”。
 * {@code trans2Qty}、{@code trans2UomName} 不在文档的字段表里，只出现在请求示例的明细里（示例 {@code "trans2Qty": 2, "trans2UomName": "套"}），
 * 照示例写。“采购入库单新增”的明细没有这两个字段，只传箱。
 * <p>
 * 批号：两份文档的明细都有选填的 {@code inventoryLotNo}（“批号”）。好生意里开了批次管理的商品不带批号会被拒绝
 * （实测答复“批号不能为空（openApi.e9000）”），所以默认带上本单的批次号（v7 5.5，如 SG20261202-1），由选项 push.lot-no 控制。
 * <p>
 * 未经实物验证：没有对着真实账套发过。联调时对不上只改这个文件（开发规格 11.5）。
 */
public final class StockInPayload {

    /**
     * 审核那一刻取到的全部原料。
     *
     * @param comments 备注；{@code null} 表示不带备注（选项 push.remark = off），报文里不出现这个字段
     * @param price    收购价格（元/箱）
     * @param amount   采购金额
     * @param unitName 计量单位，固定“箱”（v7 7.1）；数量 boxCount 与单价 price 都按它
     * @param netJin   本单总净重（斤，逐箱净重之和），进货单作为数量2 / 单位2“斤”一起上报
     * @param lotNo    批号（明细 inventoryLotNo），取本单批次号；{@code null} 表示不带（选项 push.lot-no = off）
     */
    public record Input(LocalDate bizDate, String code, String noteType, String vendorCode, String warehouseCode,
            String comments, String productCode, int boxCount, String unitName, BigDecimal price, BigDecimal taxPct,
            BigDecimal amount, String lotNo, BigDecimal netJin) {
    }

    private StockInPayload() {
    }

    /** 系统设置 invoice.type 的取值 → 文档的 noteTypeEnum；不认识的原样发，让好生意给出原因。 */
    static String noteTypeEnum(String setting) {
        if (setting == null) {
            return "NO_INVOICE";
        }
        return switch (setting) {
            case "GENERAL" -> "NORMORL_INVOICE";
            case "SPECIAL" -> "SPECIAL_INVOICE";
            default -> setting;
        };
    }

    /**
     * 发出前的最后一道检查（PUSH-3）：明细单位必须是“箱”、数量等于本单箱数；进货单还要带数量2 = 本单总净重、单位2 = “斤”。
     * 回传与重新回传都发审核时存下的报文原文，旧版本存下的报文（单位是斤、没有数量2）在这里被挡住，不会发出去。
     *
     * @return 不合格的地方；空表示可以发
     */
    public static List<String> check(ObjectMapper json, String payload, boolean goodsReceipt, Integer boxCount,
            BigDecimal netJin) {
        List<String> bad = new ArrayList<>();
        com.fasterxml.jackson.databind.JsonNode line;
        try {
            line = json.readTree(payload).path(goodsReceipt ? "goodsItems" : "detailList").path(0);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return List.of("报文读不懂");
        }
        if (line.isMissingNode()) {
            return List.of("报文没有明细");
        }
        String uom = line.path("transUomName").asText("");
        if (!BOX.equals(uom)) {
            bad.add("单位是“" + uom + "”，应为“箱”");
        }
        BigDecimal qty = num(line.get("transQty"));
        if (qty == null || boxCount == null || qty.compareTo(BigDecimal.valueOf(boxCount)) != 0) {
            bad.add("数量是 " + text(qty) + "，应为本单箱数 " + boxCount);
        }
        if (goodsReceipt) {
            String uom2 = line.path("trans2UomName").asText("");
            if (!JIN.equals(uom2)) {
                bad.add("单位2 是“" + uom2 + "”，应为“斤”");
            }
            BigDecimal qty2 = num(line.get("trans2Qty"));
            if (qty2 == null || qty2.signum() <= 0 || netJin == null || qty2.compareTo(netJin) != 0) {
                bad.add("数量2 是 " + text(qty2) + "，应为本单总净重 " + text(netJin) + " 斤");
            }
        }
        return bad;
    }

    static final String BOX = "箱";
    static final String JIN = "斤";

    private static BigDecimal num(com.fasterxml.jackson.databind.JsonNode n) {
        if (n == null || n.isNull() || n.asText().isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(n.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String text(BigDecimal n) {
        return n == null ? "空" : n.stripTrailingZeros().toPlainString();
    }

    /** 采购入库单（原有做法）。 */
    public static String build(ObjectMapper json, Input in) {
        Map<String, Object> head = new LinkedHashMap<>();
        head.put("bizDate", in.bizDate().toString());
        head.put("code", in.code());
        head.put("redBlueFlagEnum", "BLUE");
        head.put("noteTypeEnum", noteTypeEnum(in.noteType()));
        head.put("custVendorCode", in.vendorCode());
        head.put("warehouseCode", in.warehouseCode());
        if (in.comments() != null) {
            head.put("comments", in.comments());
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productCode", in.productCode());
        line.put("warehouseCode", in.warehouseCode());
        line.put("transQty", in.boxCount());
        line.put("transUomName", in.unitName());
        line.put("price", in.price());
        line.put("taxPct", in.taxPct());
        line.put("amount", in.amount());
        if (in.lotNo() != null) {
            line.put("inventoryLotNo", in.lotNo());
        }
        List<Object> detail = new ArrayList<>();
        detail.add(line);
        head.put("detailList", detail);
        try {
            return json.writeValueAsString(head);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("回传报文序列化失败", e);
        }
    }

    /** 进货单（文档“进货单新增”）：明细叫 goodsItems，多一个必填的 isFreeGift，amount 也是必填。 */
    public static String buildGoodsReceipt(ObjectMapper json, Input in) {
        Map<String, Object> head = new LinkedHashMap<>();
        head.put("bizDate", in.bizDate().toString());
        head.put("code", in.code());
        head.put("redBlueFlagEnum", "BLUE");
        head.put("noteTypeEnum", noteTypeEnum(in.noteType()));
        head.put("custVendorCode", in.vendorCode());
        head.put("warehouseCode", in.warehouseCode());
        if (in.comments() != null) {
            head.put("comments", in.comments());
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("productCode", in.productCode());
        line.put("warehouseCode", in.warehouseCode());
        line.put("isFreeGift", 0);
        line.put("transQty", in.boxCount());
        line.put("transUomName", in.unitName());
        line.put("trans2Qty", in.netJin());
        line.put("trans2UomName", JIN);
        line.put("price", in.price());
        line.put("taxPct", in.taxPct());
        line.put("amount", in.amount());
        if (in.lotNo() != null) {
            line.put("inventoryLotNo", in.lotNo());
        }
        List<Object> items = new ArrayList<>();
        items.add(line);
        head.put("goodsItems", items);
        try {
            return json.writeValueAsString(head);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("回传报文序列化失败", e);
        }
    }
}
