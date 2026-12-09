package com.egg.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import com.egg.auth.PlatformAuthService.PlatformLoginResult;
import com.egg.common.Access;
import com.egg.common.Access.Who;
import com.egg.common.PlatformUser;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 平台后台的登录（多租户方案 9.1）。拿到的 token 只能调 /api/platform/**。 */
@RestController
@RequestMapping("/api/platform/auth")
public class PlatformAuthController {

    public record PlatformLoginRequest(
            @NotBlank(message = "填写手机号") String phone,
            @NotBlank(message = "填写密码") String password) {
    }

    private final PlatformAuthService auth;

    public PlatformAuthController(PlatformAuthService auth) {
        this.auth = auth;
    }

    @Access(Who.PUBLIC)
    @PostMapping("/login")
    public PlatformLoginResult platformLogin(@Valid @RequestBody PlatformLoginRequest body) {
        return auth.login(body.phone(), body.password());
    }

    @Access(Who.PLATFORM)
    @GetMapping("/me")
    public PlatformUser platformMe(PlatformUser me) {
        return me;
    }
}
