-- 回传单据类型：审核时按系统设置 push.doc-type 记下这张单回传成好生意的哪种单据，重新回传照它发。
-- stockin = 采购入库单（原有做法），goods-receipt = 进货单。改版前已审核的单为空，按采购入库单处理。
--
-- MySQL 5.5 兼容说明：只加一个可空列，不带默认值。

ALTER TABLE purchase_order
    ADD COLUMN push_doc VARCHAR(16) NULL COMMENT '回传单据类型：stockin 采购入库单 / goods-receipt 进货单；空按采购入库单';
