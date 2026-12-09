package com.egg.auth;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.TableName;

/** 软件开发方的平台管理员（多租户方案 2.2）。与 account 分表，不属于任何公司；只在 auth 包内使用。 */
@TableName("platform_admin")
public class PlatformAdmin {

    public Long id;
    public String name;
    public String phone;
    public String passwordHash;
    public String token;
    public String tokenPwdHash;
    public LocalDateTime lastLoginAt;
}
