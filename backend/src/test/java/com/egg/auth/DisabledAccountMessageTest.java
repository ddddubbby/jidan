package com.egg.auth;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.egg.auth.AuthService.Client;
import com.egg.common.ApiException;
import com.egg.common.ErrorCode;
import com.egg.common.Role;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 单独停用的账号登录时说该找谁（多租户方案 8.1）：管理员是平台停用的，找软件服务商；磅秤员是本公司管理员停用的，找管理员。
 * 从哪个客户端登录都先报停用，客户端不符排在后面。
 */
class DisabledAccountMessageTest {

    static final String PHONE = "13900004444";
    static final String PASSWORD = "pass-123456";

    final AccountMapper accounts = mock(AccountMapper.class);
    final AuthService auth = new AuthService(accounts);

    void disabled(Role role) {
        Account a = new Account();
        a.id = 7L;
        a.tenantId = 2L;
        a.phone = PHONE;
        a.passwordHash = new BCryptPasswordEncoder().encode(PASSWORD);
        a.role = role;
        a.enabled = false;
        a.tenantEnabled = true;
        when(accounts.findByPhone(PHONE)).thenReturn(a);
    }

    void refused(Client client, String password, String message) {
        assertThatThrownBy(() -> auth.login(PHONE, password, client)).isInstanceOf(ApiException.class)
                .hasMessage(message).extracting("code").isEqualTo(ErrorCode.BAD_CREDENTIALS);
    }

    @Test
    void 停用的管理员_请联系软件服务商() {
        disabled(Role.ADMIN);
        for (Client c : Client.values()) {
            refused(c, PASSWORD, "账号已停用，请联系软件服务商");
        }
    }

    @Test
    void 停用的磅秤员_仍是请联系管理员() {
        disabled(Role.SCALE);
        for (Client c : Client.values()) {
            refused(c, PASSWORD, "账号已停用，请联系管理员");
        }
    }

    @Test
    void 密码不对时看不出账号停用了() {
        disabled(Role.ADMIN);
        refused(Client.WEB, "wrong-pass", "手机号或密码不对");
    }
}
