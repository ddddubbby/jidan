-- 登录 token 记下签发时的密码哈希（多租户方案第 6 节）。认人时要求 token_pwd_hash = password_hash：
-- 维护者直接在库里换了 password_hash，按旧密码签发的 token 立即失效，重新登录换新 token。
-- 升级前签发的 token 这一列为空，升级后各设备都要重新登录一次。
--
-- MySQL 5.5 兼容说明：只加一个可空列，不带默认值。

ALTER TABLE account
    ADD COLUMN token_pwd_hash VARCHAR(100) NULL COMMENT '签发 token 时的 password_hash；与 password_hash 不同时 token 作废';
