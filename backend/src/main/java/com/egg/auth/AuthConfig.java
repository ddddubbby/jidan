package com.egg.auth;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.egg.common.Access;
import com.egg.common.Access.Who;
import com.egg.common.ApiException;
import com.egg.common.CurrentUser;
import com.egg.common.ErrorCode;
import com.egg.common.PlatformUser;
import com.egg.common.Role;
import com.egg.tenant.TenantContext;

import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 登录拦截与当前登录人（开发规格 7.2）：每个 /api 请求带 Authorization: Bearer token，
 * 拦截器按 @Access 判断谁能调，并把当前登录人交给控制器方法的 CurrentUser 参数；
 * 同时把登录人所属公司设为这个请求的 TenantContext，请求结束时清掉（多租户方案 5.1）。
 * 标 PLATFORM 的接口只认平台管理员的 token，交给 PlatformUser 参数，不设 TenantContext（多租户方案 9.1）。
 * 两种 token 分在两张表里查：公司的 token 调平台接口、平台的 token 调公司接口，都查不到，回 401。
 * 拦截器、参数解析器与注册都放在这一个文件里，其它包新增接口只需要标 @Access。
 */
@Configuration
public class AuthConfig implements WebMvcConfigurer {

    private static final String ATTR = AuthConfig.class.getName() + ".user";
    private static final String EXPIRED = "登录已失效，请重新登录";

    static {
        // CurrentUser、PlatformUser 由拦截器注入，不是请求参数，不要出现在 OpenAPI 里
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(CurrentUser.class, PlatformUser.class);
    }

    private final AuthService auth;
    private final PlatformAuthService platform;

    public AuthConfig(AuthService auth, PlatformAuthService platform) {
        this.auth = auth;
        this.platform = platform;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new Guard()).addPathPatterns("/api/**");
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new UserArgument());
    }

    private class Guard implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
            // 没有对应控制器方法的请求（路径不存在等）放过去，由统一错误处理回 404，不必先登录才能看到“不存在”
            if (!(handler instanceof HandlerMethod method)) {
                return true;
            }
            Who who = access(method);
            if (who == Who.PUBLIC) {
                return true;
            }
            String token = bearer(req);
            if (who == Who.PLATFORM) {
                PlatformUser admin = token == null ? null : platform.byToken(token);
                if (admin == null) {
                    throw new ApiException(ErrorCode.UNAUTHENTICATED, EXPIRED);
                }
                req.setAttribute(ATTR, admin);
                return true;
            }
            CurrentUser user = token == null ? null : auth.byToken(token);
            if (user == null) {
                throw new ApiException(ErrorCode.UNAUTHENTICATED, EXPIRED);
            }
            boolean allowed = switch (who) {
                case ADMIN -> user.role() == Role.ADMIN;
                case SCALE -> user.role() == Role.SCALE;
                default -> true;
            };
            if (!allowed) {
                throw new ApiException(ErrorCode.WRONG_CLIENT, user.role() == Role.ADMIN
                        ? "管理员账号只能用 Web 管理端" : "磅秤员账号不能使用这个功能");
            }
            req.setAttribute(ATTR, user);
            TenantContext.set(user.tenantId());
            return true;
        }

        /** preHandle 放行过的请求结束时一定会走到这里，包括抛了异常的；线程回到池里之前清掉公司。 */
        @Override
        public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
            TenantContext.clear();
        }

        private Who access(HandlerMethod method) {
            Access a = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), Access.class);
            if (a == null) {
                a = AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), Access.class);
            }
            return a == null ? Who.ADMIN : a.value();
        }

        private String bearer(HttpServletRequest req) {
            String h = req.getHeader("Authorization");
            return h != null && h.startsWith("Bearer ") ? h.substring(7).trim() : null;
        }
    }

    private static class UserArgument implements HandlerMethodArgumentResolver {
        @Override
        public boolean supportsParameter(MethodParameter p) {
            return p.getParameterType() == CurrentUser.class || p.getParameterType() == PlatformUser.class;
        }

        @Override
        public Object resolveArgument(MethodParameter p, ModelAndViewContainer mav, NativeWebRequest req,
                WebDataBinderFactory binder) {
            Object user = req.getAttribute(ATTR, RequestAttributes.SCOPE_REQUEST);
            return p.getParameterType().isInstance(user) ? user : null;
        }
    }
}
