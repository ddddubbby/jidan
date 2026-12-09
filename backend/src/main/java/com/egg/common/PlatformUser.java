package com.egg.common;

/**
 * 当前登录的平台管理员（多租户方案 9.1），由登录拦截器按 platform_admin 的 token 查出。
 * 标 {@code @Access(PLATFORM)} 的控制器方法声明这个类型的参数即可拿到。不属于任何公司。
 */
public record PlatformUser(long id, String name, String phone) {
}
