package com.egg.platform;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.egg.auth.AccountController.EnabledChange;
import com.egg.auth.AccountService.AccountView;
import com.egg.auth.AccountService.WithPassword;
import com.egg.common.Access;
import com.egg.common.Access.Who;
import com.egg.common.PlatformUser;
import com.egg.platform.PlatformTenantService.CreatedTenant;
import com.egg.platform.PlatformTenantService.TenantSummary;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 平台后台：公司与公司管理员（多租户方案 9.1）。只认平台管理员的 token。 */
@Access(Who.PLATFORM)
@RestController
@RequestMapping("/api/platform/tenants")
public class PlatformTenantController {

    /** 密码规则与原话同租户 Web 的磅秤员密码（AccountController）：管理员要照着念、照着输。 */
    private static final String PASSWORD_RULE = "密码要 6 至 20 位";
    private static final String TYPABLE = "(?!\\x20)[\\x20-\\x7E]*(?<!\\x20)";
    private static final String TYPABLE_RULE = "密码只能用字母、数字和英文符号，空格只能在中间";

    public record NewTenant(
            @NotBlank(message = "填写公司名称") @Size(max = 50, message = "公司名称不超过 50 个字") String name,
            @NotNull(message = "填写首个管理员") @Valid NewAdmin admin) {
    }

    public record TenantName(
            @NotBlank(message = "填写公司名称") @Size(max = 50, message = "公司名称不超过 50 个字") String name) {
    }

    /** password 不带时由后端生成 6 位数字。 */
    public record NewAdmin(
            @NotBlank(message = "填写姓名") @Size(max = 50, message = "姓名不超过 50 个字") String name,
            @NotBlank(message = "填写 11 位手机号") @Pattern(regexp = "1\\d{10}", message = "手机号要 11 位数字") String phone,
            @Size(min = 6, max = 20, message = PASSWORD_RULE)
            @Pattern(regexp = TYPABLE, message = TYPABLE_RULE) String password) {
    }

    /** 请求体可以整个不带；不带请求体或不带 password 时由后端生成。 */
    public record ResetPassword(
            @Size(min = 6, max = 20, message = PASSWORD_RULE)
            @Pattern(regexp = TYPABLE, message = TYPABLE_RULE) String password) {
    }

    private final PlatformTenantService service;

    public PlatformTenantController(PlatformTenantService service) {
        this.service = service;
    }

    @GetMapping
    public List<TenantSummary> listTenants() {
        return service.list();
    }

    @PostMapping
    public CreatedTenant createTenant(@Valid @RequestBody NewTenant body, PlatformUser me) {
        NewAdmin a = body.admin();
        return service.create(body.name(), a.name(), a.phone(), a.password(), me.id());
    }

    @PutMapping("/{id}")
    public TenantSummary renameTenant(@PathVariable long id, @Valid @RequestBody TenantName body, PlatformUser me) {
        return service.rename(id, body.name(), me.id());
    }

    @PutMapping("/{id}/enabled")
    public TenantSummary setTenantEnabled(@PathVariable long id, @Valid @RequestBody EnabledChange body, PlatformUser me) {
        return service.setEnabled(id, body.enabled(), me.id());
    }

    @GetMapping("/{id}/admins")
    public List<AccountView> listAdmins(@PathVariable long id) {
        return service.admins(id);
    }

    @PostMapping("/{id}/admins")
    public WithPassword addAdmin(@PathVariable long id, @Valid @RequestBody NewAdmin body) {
        return service.addAdmin(id, body.name(), body.phone(), body.password());
    }

    @PostMapping("/{id}/admins/{adminId}/reset-password")
    public WithPassword resetAdminPassword(@PathVariable long id, @PathVariable long adminId,
            @Valid @RequestBody(required = false) ResetPassword body) {
        return service.resetAdminPassword(id, adminId, body == null ? null : body.password());
    }

    @PutMapping("/{id}/admins/{adminId}/enabled")
    public AccountView setAdminEnabled(@PathVariable long id, @PathVariable long adminId,
            @Valid @RequestBody EnabledChange body) {
        return service.setAdminEnabled(id, adminId, body.enabled());
    }
}
