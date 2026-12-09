package com.egg.auth;

import java.security.SecureRandom;
import java.util.HexFormat;

import com.egg.common.ApiException;
import com.egg.common.CurrentUser;
import com.egg.common.ErrorCode;
import com.egg.common.Role;
import com.egg.tenant.TenantContext;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 登录与按 token 认人（开发规格 7.2）。token 不透明、长期有效，重置密码或停用时作废；
 * 直接在库里改了 password_hash 也作废（多租户方案第 6 节）。
 * 能否使用 = 账号启用且所属公司启用（多租户方案第 8 节）。停用公司不动账号的 enabled 与 token，
 * 所以恢复公司后原来的 token 重新有效，原本单独停用的账号仍是停用。
 */
@Service
public class AuthService {

    /** 登录时声明自己是哪个客户端；角色与客户端对不上就拒绝。 */
    public enum Client {
        APP(Role.SCALE, "这个账号只能用 Web 管理端"),
        WEB(Role.ADMIN, "磅秤员账号只能用 APP");

        final Role allowed;
        final String refusal;

        Client(Role allowed, String refusal) {
            this.allowed = allowed;
            this.refusal = refusal;
        }
    }

    public record LoginResult(String token, String name, Role role) {
    }

    /** 公司停用时，登录被拒与已登录设备的下一次请求都显示这句。 */
    public static final String TENANT_DISABLED = "公司账号已停用，请联系软件服务商";

    /** 账号单独停用时找谁：管理员由平台（软件服务商）停用，磅秤员由本公司的管理员停用（多租户方案 2.1、8.1）。 */
    static String accountDisabled(Role role) {
        return switch (role) {
            case ADMIN -> "账号已停用，请联系软件服务商";
            case SCALE -> "账号已停用，请联系管理员";
        };
    }

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final SecureRandom random = new SecureRandom();
    private final AccountMapper accounts;

    public AuthService(AccountMapper accounts) {
        this.accounts = accounts;
    }

    public LoginResult login(String phone, String password, Client client) {
        Account a = accounts.findByPhone(phone);
        // 手机号不存在与密码错误给同一个提示，不透露哪个手机号开过账号
        if (a == null || !encoder.matches(password, a.passwordHash)) {
            throw new ApiException(ErrorCode.BAD_CREDENTIALS, "手机号或密码不对");
        }
        if (!a.enabled) {
            throw new ApiException(ErrorCode.BAD_CREDENTIALS, accountDisabled(a.role));
        }
        // 和账号停用一样放在密码之后：不知道密码的人看不出某个手机号属于哪家公司、这家是否停用
        if (!a.tenantEnabled) {
            throw new ApiException(ErrorCode.BAD_CREDENTIALS, TENANT_DISABLED);
        }
        // 角色检查放在密码之后：不知道密码的人看不出某个手机号是管理员
        if (a.role != client.allowed) {
            throw new ApiException(ErrorCode.WRONG_CLIENT, client.refusal);
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String token = TenantContext.call(a.tenantId, () -> {
            accounts.touchLogin(a.id, HexFormat.of().formatHex(raw));
            return accounts.selectById(a.id).token;
        });
        return new LoginResult(token, a.name, a.role);
    }

    /**
     * 查不到（token 不对、已被清空、账号已停用、签发后密码哈希变了）返回 null，由拦截器统一回 401。
     * 所属公司停用时直接抛 401，message 写明原因。
     */
    public CurrentUser byToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        Account a = accounts.findByToken(token);
        if (a == null) {
            return null;
        }
        if (!a.tenantEnabled) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED, TENANT_DISABLED);
        }
        return new CurrentUser(a.id, a.name, a.phone, a.role, a.tenantId);
    }
}
