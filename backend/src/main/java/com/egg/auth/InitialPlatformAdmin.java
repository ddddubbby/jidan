package com.egg.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 初始平台管理员（多租户方案 9.1），写法照 {@link InitialAdmin}：启动时库里没有任何平台管理员，才用环境变量建一个；
 * 已有时什么都不做，改环境变量不会改掉已有平台管理员的密码。平台管理员只有这一种建法，不做管理页面；
 * 忘了密码：删掉 platform_admin 里那一行，设好 EGG_PLATFORM_* 后重启，旧登录随之失效（方案 2.2）。
 */
@Component
@Order(2)
public class InitialPlatformAdmin implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(InitialPlatformAdmin.class);

    private final PlatformAdminMapper admins;
    private final String phone;
    private final String password;
    private final String name;

    public InitialPlatformAdmin(PlatformAdminMapper admins,
            @Value("${egg.platform.phone:}") String phone,
            @Value("${egg.platform.password:}") String password,
            @Value("${egg.platform.name:平台管理员}") String name) {
        this.admins = admins;
        this.phone = phone;
        this.password = password;
        this.name = name;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (admins.selectCount(null) > 0) {
            return;
        }
        if (phone.isBlank() || password.isBlank()) {
            log.warn("还没有平台管理员，且没有设置 EGG_PLATFORM_PHONE、EGG_PLATFORM_PASSWORD，没人能登录平台后台。设置后重启即可");
            return;
        }
        PlatformAdmin a = new PlatformAdmin();
        a.name = name;
        a.phone = phone;
        a.passwordHash = new BCryptPasswordEncoder().encode(password);
        admins.insert(a);
        log.info("已创建初始平台管理员 {}", name);
    }
}
