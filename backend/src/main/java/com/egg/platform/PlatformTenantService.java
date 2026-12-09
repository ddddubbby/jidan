package com.egg.platform;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.egg.auth.Account;
import com.egg.auth.AccountMapper;
import com.egg.auth.AccountService.AccountView;
import com.egg.auth.AccountService.WithPassword;
import com.egg.common.ApiException;
import com.egg.common.ErrorCode;
import com.egg.common.Role;
import com.egg.tenant.TenantContext;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 平台管理员管公司与公司管理员（多租户方案 2.3、9.1）：开通、改名、停用、恢复公司；新增、重置密码、停用公司管理员。
 * 平台请求没有当前公司，动某家的账号时用 {@link TenantContext#call} 进到那一家，多租户插件就只让碰这家的账号，
 * 别家的管理员 id 在这里一律“不存在”。只返回公司与账号的概况，不碰业务数据。磅秤员归公司管理员管，平台不管。
 * account.updated_by 记的是改动人的账号 id，平台管理员不是账号，平台改的账号这一列记 NULL。
 */
@Service
public class PlatformTenantService {

    public record TenantSummary(long id, String name, boolean enabled, int adminCount, int scaleCount,
            LocalDateTime lastLoginAt, boolean chanjetFilled) {
    }

    /** 新建公司的结果：首个管理员的密码只在这一次响应里出现。 */
    public record CreatedTenant(TenantSummary tenant, AccountView account, String password) {
    }

    /**
     * 好生意连接的必填项各填了没有。填齐 = appKey、appSecret、账套 ID 都有，软证书与 openToken 至少有一个。
     * 只看非空，不细分 token 取法（ticket 还要消息加解密密钥），缺项的准确原因在同步与回传时报。
     */
    record ChanjetFilled(boolean appKey, boolean appSecret, boolean bookId, boolean certificate, boolean openToken) {
        static final ChanjetFilled NONE = new ChanjetFilled(false, false, false, false, false);

        ChanjetFilled or(ChanjetFilled o) {
            return new ChanjetFilled(appKey || o.appKey, appSecret || o.appSecret, bookId || o.bookId,
                    certificate || o.certificate, openToken || o.openToken);
        }

        boolean complete() {
            return appKey && appSecret && bookId && (certificate || openToken);
        }
    }

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final SecureRandom random = new SecureRandom();
    private final TenantMapper tenants;
    private final AccountMapper accounts;
    /** 1 号公司在 tenant_chanjet 里没填的项读环境变量 CHANJET_*（多租户方案 7.1），别家不读。 */
    private final ChanjetFilled defaultTenantEnv;

    public PlatformTenantService(TenantMapper tenants, AccountMapper accounts,
            @Value("${egg.chanjet.app-key:}") String appKey, @Value("${egg.chanjet.app-secret:}") String appSecret,
            @Value("${egg.chanjet.book-id:}") String bookId, @Value("${egg.chanjet.certificate:}") String certificate,
            @Value("${egg.chanjet.open-token:}") String openToken) {
        this.tenants = tenants;
        this.accounts = accounts;
        this.defaultTenantEnv = new ChanjetFilled(!appKey.isBlank(), !appSecret.isBlank(), !bookId.isBlank(),
                !certificate.isBlank(), !openToken.isBlank());
    }

    public List<TenantSummary> list() {
        return tenants.summaries(null).stream().map(this::summary).toList();
    }

    /** 公司和首个管理员同在一个事务里：手机号已被占用时公司也不留下。 */
    @Transactional
    public CreatedTenant create(String name, String adminName, String adminPhone, String password, long by) {
        Tenant t = new Tenant();
        t.name = name.trim();
        t.enabled = true;
        t.updatedBy = by;
        try {
            tenants.insert(t);
        } catch (DuplicateKeyException e) {
            throw ApiException.invalid("已有同名的公司");
        }
        WithPassword admin = addAdmin(t.id, adminName, adminPhone, password);
        return new CreatedTenant(summary(t.id), admin.account(), admin.password());
    }

    public TenantSummary rename(long id, String name, long by) {
        requireTenant(id);
        Tenant t = new Tenant();
        t.id = id;
        t.name = name.trim();
        t.updatedBy = by;
        try {
            tenants.updateById(t);
        } catch (DuplicateKeyException e) {
            throw ApiException.invalid("已有同名的公司");
        }
        return summary(id);
    }

    /** 只改公司的 enabled，不动它下面账号的 enabled 与 token：恢复后原来的登录照常，单独停用的仍停用（方案 8.1）。 */
    public TenantSummary setEnabled(long id, boolean enabled, long by) {
        requireTenant(id);
        Tenant t = new Tenant();
        t.id = id;
        t.enabled = enabled;
        t.updatedBy = by;
        tenants.updateById(t);
        return summary(id);
    }

    public List<AccountView> admins(long tenantId) {
        requireTenant(tenantId);
        return TenantContext.call(tenantId, () -> accounts.selectList(
                Wrappers.<Account>query().eq("role", Role.ADMIN.name()).orderByAsc("id")))
                .stream().map(PlatformTenantService::view).toList();
    }

    /** password 为 null 时生成；不为 null 时已在接口上校验过，原样使用。 */
    public WithPassword addAdmin(long tenantId, String name, String phone, String password) {
        requireTenant(tenantId);
        String chosen = chosenOrGenerated(password);
        Account a = new Account();
        a.name = name.trim();
        a.phone = phone;
        a.passwordHash = encoder.encode(chosen);
        a.role = Role.ADMIN;
        a.enabled = true;
        a.updatedAt = LocalDateTime.now();
        try {
            TenantContext.run(tenantId, () -> accounts.insert(a));
        } catch (DuplicateKeyException e) {
            // 手机号全系统唯一，不说被哪家占用（方案 8.3）
            throw ApiException.invalid("这个手机号已有账号");
        }
        return new WithPassword(view(a), chosen);
    }

    /** 清掉 token：这个管理员在所有设备上的登录立即失效。 */
    public WithPassword resetAdminPassword(long tenantId, long adminId, String password) {
        requireTenant(tenantId);
        String chosen = chosenOrGenerated(password);
        return TenantContext.call(tenantId, () -> {
            requireAdmin(adminId);
            accounts.changeAndRevoke(adminId, encoder.encode(chosen), null, null);
            return new WithPassword(view(accounts.selectById(adminId)), chosen);
        });
    }

    public AccountView setAdminEnabled(long tenantId, long adminId, boolean enabled) {
        requireTenant(tenantId);
        return TenantContext.call(tenantId, () -> {
            requireAdmin(adminId);
            accounts.changeAndRevoke(adminId, null, enabled, null);
            return view(accounts.selectById(adminId));
        });
    }

    private void requireTenant(long id) {
        if (tenants.selectById(id) == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "公司不存在");
        }
    }

    /** 在当前公司里找管理员：别家的、磅秤员的 id 都算不存在。 */
    private void requireAdmin(long id) {
        Account a = accounts.selectById(id);
        if (a == null || a.role != Role.ADMIN) {
            throw new ApiException(ErrorCode.NOT_FOUND, "账号不存在");
        }
    }

    private TenantSummary summary(long id) {
        return summary(tenants.summaries(id).get(0));
    }

    private TenantSummary summary(TenantMapper.Row r) {
        ChanjetFilled filled = new ChanjetFilled(r.hasAppKey, r.hasAppSecret, r.hasBookId, r.hasCertificate, r.hasOpenToken)
                .or(r.id == TenantContext.DEFAULT_TENANT ? defaultTenantEnv : ChanjetFilled.NONE);
        return new TenantSummary(r.id, r.name, r.enabled, r.adminCount, r.scaleCount, r.lastLoginAt, filled.complete());
    }

    /** 平台没定时生成 6 位数字，与磅秤员的生成规则相同。 */
    private String chosenOrGenerated(String password) {
        return password != null ? password : String.valueOf(100000 + random.nextInt(900000));
    }

    private static AccountView view(Account a) {
        return new AccountView(a.id, a.name, a.phone, a.enabled, a.lastLoginAt);
    }
}
