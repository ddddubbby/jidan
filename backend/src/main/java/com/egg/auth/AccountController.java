package com.egg.auth;

import static com.egg.auth.AccountPassword.LENGTH_RULE;
import static com.egg.auth.AccountPassword.MAX;
import static com.egg.auth.AccountPassword.MIN;
import static com.egg.auth.AccountPassword.TYPABLE;
import static com.egg.auth.AccountPassword.TYPABLE_RULE;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.egg.auth.AccountService.AccountView;
import com.egg.auth.AccountService.WithPassword;
import com.egg.common.CurrentUser;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 磅秤员账号管理，仅管理员（不标 @Access 即默认仅管理员）。 */
@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    /**
     * password 不带时由后端生成 6 位数字（多租户方案 9.3：租户管理员可以自己定，旧客户端不带）。
     * 姓名进来先去掉首尾空白（String.strip，全角空格也算），只剩空白的由 @NotBlank 回“填写姓名”。
     */
    public record NewAccount(
            @NotBlank(message = "填写姓名") String name,
            @NotBlank(message = "填写 11 位手机号") @Pattern(regexp = "1\\d{10}", message = "手机号要 11 位数字") String phone,
            @Size(min = MIN, max = MAX, message = LENGTH_RULE)
            @Pattern(regexp = TYPABLE, message = TYPABLE_RULE) String password) {
        public NewAccount {
            name = name == null ? null : name.strip();
        }
    }

    /** 重置密码的请求体可以整个不带；不带请求体或不带 password 时由后端生成。 */
    public record NewPassword(
            @Size(min = MIN, max = MAX, message = LENGTH_RULE)
            @Pattern(regexp = TYPABLE, message = TYPABLE_RULE) String password) {
    }

    public record EnabledChange(@NotNull(message = "缺少启用状态") Boolean enabled) {
    }

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    @GetMapping
    public List<AccountView> list() {
        return service.listScale();
    }

    @PostMapping
    public WithPassword create(@Valid @RequestBody NewAccount body, CurrentUser me) {
        return service.create(body.name(), body.phone(), body.password(), me.id());
    }

    @PostMapping("/{id}/reset-password")
    public WithPassword resetPassword(@PathVariable long id, @Valid @RequestBody(required = false) NewPassword body,
            CurrentUser me) {
        return service.resetPassword(id, body == null ? null : body.password(), me.id());
    }

    @PutMapping("/{id}/enabled")
    public AccountView setEnabled(@PathVariable long id, @Valid @RequestBody EnabledChange body, CurrentUser me) {
        return service.setEnabled(id, body.enabled(), me.id());
    }
}
