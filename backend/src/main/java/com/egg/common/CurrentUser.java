package com.egg.common;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * 当前登录人，由登录拦截器按 token 查出。控制器方法直接声明这个类型的参数即可拿到。
 * tenantId 是所属公司（多租户方案第 5 节），拦截器据此设好 TenantContext；不出现在 {@code GET /auth/me} 的响应里。
 */
public record CurrentUser(long id, String name, String phone, Role role, @JsonIgnore long tenantId) {
}
