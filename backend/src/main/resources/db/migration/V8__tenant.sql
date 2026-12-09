-- 多租户（多租户方案第 4 节）：一套部署服务多家收蛋公司，共享库共享表，按 tenant_id 隔离。
-- 1. 新建 tenant（公司）、tenant_chanjet（每家的好生意连接）、platform_admin（开发方的平台管理员）。
-- 2. 除这三张表与 flyway_schema_history 外，每张表加 tenant_id。已有数据全部属于 1 号公司“默认公司”：
--    先带 DEFAULT 1 加列回填，再去掉默认值，以后插入必须写明属于哪家（后端由多租户插件自动带上）。
-- 3. 唯一约束按方案 4.2 改为“每家各自唯一”：好生意编码、选项键、批次号、单号；手机号仍全系统唯一。
--    chanjet_auth 改为每家一行（主键 tenant_id），app_key 留作普通列。
-- 4. 已有唯一约束以 tenant_id 开头的表不另建 tenant_id 索引，其余表单独建一个。
--
-- MySQL 5.5 兼容说明：
-- 1. 新表各只有 updated_at 一个自动时间列，用 TIMESTAMP；platform_admin.last_login_at 用 DATETIME NULL，不带默认值。
-- 2. 索引都远小于 767 字节：最长的是 (tenant_id, opt_key)，8 + 80×4 = 328 字节。
-- 3. 去默认值用 ALTER COLUMN ... DROP DEFAULT，5.5 支持。
-- 4. chanjet_auth 原来每个 appKey 一行，换过 appKey 的库会有多行，全回填成 1 号公司后主键会冲突。
--    改主键前只留最近更新的一行（同一秒的按 app_key 取大的），删多余行用自连接的 DELETE，
--    不用子查询引用被删的表（5.5 报 "You can't specify target table"）。删掉的只是旧 appKey 的换票状态，
--    当前 appKey 的 appTicket 开放平台会定时重推。
-- 5. 脚本里有中文（“默认公司”、表与列的注释）。手工执行时 mysql 客户端的默认字符集可能是 latin1，
--    会把中文存成双重编码，所以开头先 SET NAMES utf8mb4（5.5.3 起支持）。Flyway 的连接本来就是 utf8mb4，不受影响。

SET NAMES utf8mb4;

CREATE TABLE tenant (
                        id         BIGINT      NOT NULL AUTO_INCREMENT,
                        name       VARCHAR(50) NOT NULL,
                        enabled    TINYINT(1)  NOT NULL DEFAULT 1,
                        updated_by BIGINT      NULL COMMENT '平台管理员 id',
                        updated_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                        PRIMARY KEY (id),
                        UNIQUE KEY uk_tenant_name (name)
) DEFAULT CHARSET = utf8mb4 COMMENT = '收蛋公司；停用后它的管理员和磅秤员都登录不了，账号本身的状态不动';

INSERT INTO tenant (id, name) VALUES (1, '默认公司');

CREATE TABLE tenant_chanjet (
                                tenant_id   BIGINT        NOT NULL,
                                mode        VARCHAR(10)   NULL COMMENT 'fake / real；空则跟随 CHANJET_MODE',
                                app_key     VARCHAR(100)  NULL,
                                app_secret  VARCHAR(200)  NULL,
                                book_id     VARCHAR(50)   NULL,
                                open_token  VARCHAR(2540) NULL,
                                certificate VARCHAR(2000) NULL,
                                encrypt_key VARCHAR(100)  NULL,
                                token_mode  VARCHAR(20)   NULL,
                                updated_at  TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                                PRIMARY KEY (tenant_id)
) DEFAULT CHARSET = utf8mb4 COMMENT = '每家公司的好生意连接设置；1 号公司没有这一行时读环境变量 CHANJET_*';

CREATE TABLE platform_admin (
                                id             BIGINT       NOT NULL AUTO_INCREMENT,
                                name           VARCHAR(50)  NOT NULL,
                                phone          VARCHAR(20)  NOT NULL,
                                password_hash  VARCHAR(100) NOT NULL,
                                token          VARCHAR(64)  NULL,
                                token_pwd_hash VARCHAR(100) NULL COMMENT '签发 token 时的 password_hash；与 password_hash 不同时 token 作废',
                                last_login_at  DATETIME     NULL,
                                PRIMARY KEY (id),
                                UNIQUE KEY uk_platform_admin_phone (phone),
                                KEY idx_platform_admin_token (token)
) DEFAULT CHARSET = utf8mb4 COMMENT = '软件开发方的平台管理员；与 account 分表，两边的 token 互不通用';

-- ---------------------------------------------------------------- 各表加 tenant_id，已有数据归 1 号公司

ALTER TABLE account
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_account_tenant (tenant_id);

ALTER TABLE product
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP INDEX uk_product_hs_code,
    ADD UNIQUE KEY uk_product_hs_code (tenant_id, hs_code);

ALTER TABLE vendor
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP INDEX uk_vendor_hs_code,
    ADD UNIQUE KEY uk_vendor_hs_code (tenant_id, hs_code);

ALTER TABLE vendor_phone
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_vendor_phone_tenant (tenant_id);

ALTER TABLE customer
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP INDEX uk_customer_hs_code,
    ADD UNIQUE KEY uk_customer_hs_code (tenant_id, hs_code);

ALTER TABLE warehouse
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP INDEX uk_warehouse_hs_code,
    ADD UNIQUE KEY uk_warehouse_hs_code (tenant_id, hs_code);

ALTER TABLE spec
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_spec_tenant (tenant_id);

ALTER TABLE tare_box
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_tare_box_tenant (tenant_id);

-- (price_date, spec_id) 唯一不变：spec_id 本身就属于某一家
ALTER TABLE base_price
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_base_price_tenant (tenant_id);

ALTER TABLE pricing_rule
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_pricing_rule_tenant (tenant_id);

-- 主键三列不变：rule_id、spec_id 本身就属于某一家
ALTER TABLE rule_price
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_rule_price_tenant (tenant_id);

ALTER TABLE `option`
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP INDEX uk_option_key,
    ADD UNIQUE KEY uk_option_key (tenant_id, opt_key);

-- 每家的批次号各自从 1 起
ALTER TABLE batch_seq
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (tenant_id, biz_date);

-- 两家可以有相同的 CGRK… 单号，它们回传到不同的账套
ALTER TABLE purchase_order
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    DROP INDEX uk_order_code,
    ADD UNIQUE KEY uk_order_code (tenant_id, code),
    DROP INDEX uk_order_batch_no,
    ADD UNIQUE KEY uk_order_batch_no (tenant_id, batch_no);

ALTER TABLE weigh_record
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1,
    ADD KEY idx_weigh_record_tenant (tenant_id);

ALTER TABLE chanjet_auth
    ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 1;

DELETE older FROM chanjet_auth older
    JOIN chanjet_auth newer ON newer.tenant_id = older.tenant_id
        AND (newer.updated_at > older.updated_at
            OR (newer.updated_at = older.updated_at AND newer.app_key > older.app_key));

ALTER TABLE chanjet_auth
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (tenant_id);

-- ---------------------------------------------------------------- 回填完毕，去掉默认值

ALTER TABLE account ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE product ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE vendor ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE vendor_phone ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE customer ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE warehouse ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE spec ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE tare_box ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE base_price ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE pricing_rule ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE rule_price ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE `option` ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE batch_seq ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE purchase_order ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE weigh_record ALTER COLUMN tenant_id DROP DEFAULT;
ALTER TABLE chanjet_auth ALTER COLUMN tenant_id DROP DEFAULT;
