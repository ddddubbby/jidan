package com.egg.platform;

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

import com.egg.auth.AccountController.EnabledChange;
import com.egg.auth.AccountService.AccountView;
import com.egg.auth.AccountService.WithPassword;
import com.egg.chanjet.TenantChanjetSettings.ChanjetForm;
import com.egg.chanjet.TenantChanjetSettings.ChanjetView;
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

/** 平台后台：公司、公司管理员与公司的好生意连接（多租户方案 9.1）。只认平台管理员的 token。 */
@Access(Who.PLATFORM)
@RestController
@RequestMapping("/api/platform/tenants")
public class PlatformTenantController {

    /** 公司名称、姓名进来先去掉首尾空白（String.strip，全角空格也算），只剩空白的由 @NotBlank 回原话；下同。 */
    public record NewTenant(
            @NotBlank(message = "填写公司名称") @Size(max = 50, message = "公司名称不超过 50 个字") String name,
            @NotNull(message = "填写首个管理员") @Valid NewAdmin admin) {
        public NewTenant {
            name = name == null ? null : name.strip();
        }
    }

    public record TenantName(
            @NotBlank(message = "填写公司名称") @Size(max = 50, message = "公司名称不超过 50 个字") String name) {
        public TenantName {
            name = name == null ? null : name.strip();
        }
    }

    /** password 不带时由后端生成 6 位数字。 */
    public record NewAdmin(
            @NotBlank(message = "填写姓名") @Size(max = 50, message = "姓名不超过 50 个字") String name,
            @NotBlank(message = "填写 11 位手机号") @Pattern(regexp = "1\\d{10}", message = "手机号要 11 位数字") String phone,
            @Size(min = MIN, max = MAX, message = LENGTH_RULE)
            @Pattern(regexp = TYPABLE, message = TYPABLE_RULE) String password) {
        public NewAdmin {
            name = name == null ? null : name.strip();
        }
    }

    /** 请求体可以整个不带；不带请求体或不带 password 时由后端生成。 */
    public record ResetPassword(
            @Size(min = MIN, max = MAX, message = LENGTH_RULE)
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

    @GetMapping("/{id}/chanjet")
    public ChanjetView tenantChanjet(@PathVariable long id) {
        return service.viewChanjet(id);
    }

    @PutMapping("/{id}/chanjet")
    public ChanjetView saveTenantChanjet(@PathVariable long id, @RequestBody ChanjetForm body) {
        return service.saveChanjet(id, body);
    }

    @PutMapping("/{id}/admins/{adminId}/enabled")
    public AccountView setAdminEnabled(@PathVariable long id, @PathVariable long adminId,
            @Valid @RequestBody EnabledChange body) {
        return service.setAdminEnabled(id, adminId, body.enabled());
    }
}
