package com.egg.auth;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.egg.common.Role;

/** 磅秤员与管理员同表（开发规格 5.1）。只在 auth 与平台后台（platform 包）内使用，对外的响应用 AccountView，不带密码与 token。 */
@TableName("account")
public class Account {

    public Long id;
    /** 所属公司。插入时不用填，多租户插件按当前公司补上。 */
    public Long tenantId;
    public String name;
    public String phone;
    public String passwordHash;
    public Role role;
    public Boolean enabled;
    public String token;
    public LocalDateTime lastLoginAt;
    public Long updatedBy;
    public LocalDateTime updatedAt;
    /** 所属公司是否启用：不是 account 的列，只有登录与按 token 认人时联表查出来（多租户方案第 8 节）。 */
    @TableField(exist = false)
    public Boolean tenantEnabled;
}
