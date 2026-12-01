package com.egg.pricing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 一条规则某一天单独改过的行情价（元/箱），只对改价时规则所属的规格 {@code specId} 生效。没有这一行，规则这一天就跟随
 * 同规格的基准价；保存这一天这个规格的基准价时，这一行被删掉（复位），不管规则现在属于哪个规格。
 */
public class RulePrice {
    public Long ruleId;
    public Long specId;
    public LocalDate priceDate;
    public BigDecimal price;
    public Long updatedBy;
    public LocalDateTime updatedAt;
}
