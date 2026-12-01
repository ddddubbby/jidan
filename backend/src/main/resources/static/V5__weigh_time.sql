-- 逐箱流水记下每箱的称重时间（FB-13a）。
-- APP 提交时带每箱的称重时间；旧版 APP 提交时不带，改版前的单也没有，这一列为空。
-- Web 自建单记提交那一刻；Web 修改时原有的箱沿用原来的时间，新加的箱记保存那一刻。
-- 时间是北京时间（后端时区 Asia/Shanghai），精确到秒。
--
-- MySQL 5.5 兼容说明：只加一个可空列，不带默认值。5.5 的 DATETIME 不能带 DEFAULT CURRENT_TIMESTAMP，也没有小数秒。

ALTER TABLE weigh_record
    ADD COLUMN weighed_at DATETIME NULL COMMENT '称重时间（北京时间）；旧版 APP 提交与改版前的单为空';
