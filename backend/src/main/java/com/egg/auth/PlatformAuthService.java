package com.egg.auth;

import java.security.SecureRandom;
import java.util.HexFormat;

import com.egg.common.ApiException;
import com.egg.common.ErrorCode;
import com.egg.common.PlatformUser;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 平台管理员的登录与按 token 认人（多租户方案 9.1），规则同 {@link AuthService}：BCrypt，token 长期有效、多台设备共用一个，
 * 直接在库里改了 password_hash 后旧 token 作废。平台管理员不属于任何公司，没有客户端类型与停用状态。
 */
@Service
public class PlatformAuthService {

    public record PlatformLoginResult(String token, String name) {
    }

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final SecureRandom random = new SecureRandom();
    private final PlatformAdminMapper admins;

    public PlatformAuthService(PlatformAdminMapper admins) {
        this.admins = admins;
    }

    public PlatformLoginResult login(String phone, String password) {
        PlatformAdmin a = admins.findByPhone(phone);
        if (a == null || !encoder.matches(password, a.passwordHash)) {
            throw new ApiException(ErrorCode.BAD_CREDENTIALS, "手机号或密码不对");
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        admins.touchLogin(a.id, HexFormat.of().formatHex(raw));
        return new PlatformLoginResult(admins.selectById(a.id).token, a.name);
    }

    /** 查不到（token 不对、签发后密码哈希变了）返回 null，由拦截器统一回 401。 */
    public PlatformUser byToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        PlatformAdmin a = admins.findByToken(token);
        return a == null ? null : new PlatformUser(a.id, a.name, a.phone);
    }
}
