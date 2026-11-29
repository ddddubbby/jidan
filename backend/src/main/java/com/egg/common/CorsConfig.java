package com.egg.common;

import java.util.Arrays;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨域放行（Web 前端与后端不同端口时必需）：页面在 Tomcat 的 80，接口在后端的 8001。
 * 登录态是 Authorization: Bearer token，不是 Cookie，所以不开 allowCredentials。
 * 来源列表配在 application.yml 的 egg.web-origins，可用环境变量 EGG_WEB_ORIGINS 覆盖。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    private final String[] origins;

    public CorsConfig(@Value("${egg.web-origins:}") String origins) {
        this.origins = Arrays.stream(origins.split(","))
                .map(String::trim)
                .filter(o -> !o.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // 预检请求由 Spring 的 PreFlightHandler 处理，不经过 AuthConfig 的登录拦截器
        registry.addMapping("/api/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type")
                .maxAge(3600);
    }
}