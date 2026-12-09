-- 登录 token 记下签发时的密码哈希（多租户方案第 6 节）。认人时要求 token_pwd_hash = password_hash：
-- 维护者直接在库里换了 password_hash，按旧密码签发的 token 立即失效，重新登录换新 token。
-- 升级前已签发的 token 按现在的密码哈希回填，升级后各设备不用重新登录：现场磅秤员不一定还记得初始密码，
-- 强制重新登录会卡住收蛋。代价是升级前就被直接改库换过密码的账号，旧 token 仍有效，管理员重置一次密码即可。
--
-- MySQL 5.5 兼容说明：只加一个可空列，不带默认值。

ALTER TABLE account
    ADD COLUMN token_pwd_hash VARCHAR(100) NULL COMMENT '签发 token 时的 password_hash；与 password_hash 不同时 token 作废';

UPDATE account SET token_pwd_hash = password_hash WHERE token IS NOT NULL AND token <> '';
