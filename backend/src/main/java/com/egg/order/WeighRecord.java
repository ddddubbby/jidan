package com.egg.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 逐箱流水。seq 就是箱贴二维码里的批次序号。
 * groupNo / groupK：同一次合并称重的几箱共用一个称重组号，k 是那次称的箱数。
 */
public class WeighRecord {
    public Long id;
    public Long orderId;
    public Integer seq;
    public BigDecimal netJin;
    /** 手录的箱没有毛重 */
    public BigDecimal grossJin;
    public BigDecimal tareJin;
    public String tareName;
    public Integer groupNo;
    public Integer groupK;
    public Boolean manual;
    /** 手录前秤给出的净重；手工加的箱与 Web 自建单为空 */
    public BigDecimal rawJin;
    public Boolean printed;
    /** 称重时间（北京时间）。旧版 APP 提交的箱与改版前的单为空；Web 自建与补录的箱是录入时间 */
    public LocalDateTime weighedAt;
}
