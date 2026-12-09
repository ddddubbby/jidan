package com.egg.tenant;

import java.util.function.Supplier;

/**
 * 当前代码以哪家公司的身份读写库（多租户方案 5.1）。多租户插件按它给每条 SQL 加 tenant_id 条件。
 * <ul>
 * <li>登录后的请求：登录拦截器认出登录人后 {@link #set}，请求结束时 {@link #clear}。</li>
 * <li>不经登录的地方（启动任务、好生意推送、平台新建公司）：用 {@link #call} / {@link #run} 以某家身份执行一段代码。</li>
 * </ul>
 * 取不到时直接抛 {@link Missing}，绝不当作“全部公司”：漏设的地方在测试里就报错，而不是悄悄查出所有公司的数据。
 */
public final class TenantContext {

    /** 1 号公司“默认公司”：升级前的数据都归它（V8），初始管理员、演示数据也建在这家。 */
    public static final long DEFAULT_TENANT = 1L;

    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    /** 没有当前公司时读写租户表抛这个。 */
    public static final class Missing extends IllegalStateException {
        Missing() {
            super("没有当前公司：不在登录后的请求里，也没有用 TenantContext.call 指定公司");
        }
    }

    public static long current() {
        Long id = CURRENT.get();
        if (id == null) {
            throw new Missing();
        }
        return id;
    }

    /** 以 tenantId 这家的身份执行 work，结束后恢复原来的公司（原来没有就清掉）。 */
    public static <T> T call(long tenantId, Supplier<T> work) {
        Long outer = CURRENT.get();
        CURRENT.set(tenantId);
        try {
            return work.get();
        } finally {
            if (outer == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(outer);
            }
        }
    }

    public static void run(long tenantId, Runnable work) {
        call(tenantId, () -> {
            work.run();
            return null;
        });
    }

    /** 只给登录拦截器用：这个请求剩下的部分都以登录人所属公司的身份执行，请求结束必须 {@link #clear}。 */
    public static void set(long tenantId) {
        CURRENT.set(tenantId);
    }

    public static void clear() {
        CURRENT.remove();
    }
}
