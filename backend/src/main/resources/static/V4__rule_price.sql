-- 规则行情价（0.2.2-1.2）。每日基准价是同规格所有规则当天的默认行情价，每条规则可以单独改自己某一天的行情价。
-- 本表只存单独改过的价：计价时先查这里，没有就用当天同规格的 base_price。
-- 保存某天某规格的基准价时，同一个事务里删掉这一天、这个规格所有规则在本表的行，即“基准价变动，复位所有规则”。
--
-- MySQL 5.5 兼容说明：
-- 1. 只有 updated_at 一个自动时间列，用 TIMESTAMP（5.5 的 DATETIME 不能带 DEFAULT CURRENT_TIMESTAMP）。
-- 2. 主键 (rule_id, price_date) 是 BIGINT + DATE，共 11 字节，远小于 5.5 InnoDB 索引 767 字节的上限。

CREATE TABLE rule_price (
                            rule_id    BIGINT         NOT NULL,
                            price_date DATE           NOT NULL,
                            price      DECIMAL(12, 2) NOT NULL COMMENT '这条规则这一天的行情价（元/箱）',
                            updated_by BIGINT         NULL,
                            updated_at TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                            PRIMARY KEY (rule_id, price_date)
) DEFAULT CHARSET = utf8mb4 COMMENT = '规则单独改过的行情价；没有行就是跟随当天同规格的基准价';
