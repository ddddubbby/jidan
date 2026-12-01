-- 规则行情价（0.2.2-1.2）。每日基准价是同规格所有规则当天的默认行情价，每条规则可以单独改自己某一天的行情价。
-- 本表只存单独改过的价，并记下改价时规则所属的规格：计价时只取与单据规格相同的那一行，没有就用当天同规格的 base_price。
-- 规则后来改了规格，这一行仍只作用于原来的规格。
-- 保存某天某规格的基准价时，同一个事务里删掉本表这一天、这个规格的行，即“基准价变动，复位所有规则”。
--
-- MySQL 5.5 兼容说明：
-- 1. 只有 updated_at 一个自动时间列，用 TIMESTAMP（5.5 的 DATETIME 不能带 DEFAULT CURRENT_TIMESTAMP）。
-- 2. 主键 (price_date, spec_id, rule_id) 是 DATE + BIGINT + BIGINT，共 19 字节，远小于 5.5 InnoDB 索引 767 字节的上限。
--    复位按 (price_date, spec_id) 删、计价按三列取，都走主键。

CREATE TABLE rule_price (
                            price_date DATE           NOT NULL,
                            spec_id    BIGINT         NOT NULL COMMENT '改价时规则所属的规格；只对这个规格的单子生效',
                            rule_id    BIGINT         NOT NULL,
                            price      DECIMAL(12, 2) NOT NULL COMMENT '这条规则这一天、这个规格的行情价（元/箱）',
                            updated_by BIGINT         NULL,
                            updated_at TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                            PRIMARY KEY (price_date, spec_id, rule_id)
) DEFAULT CHARSET = utf8mb4 COMMENT = '规则单独改过的行情价；没有行就是跟随当天同规格的基准价';
