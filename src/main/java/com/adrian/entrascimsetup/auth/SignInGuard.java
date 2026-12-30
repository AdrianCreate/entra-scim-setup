package com.adrian.entrascimsetup.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Only a signed-in admin may use anything under /api. This matters because the tunnel that lets Entra
 * reach our SCIM receiver makes the whole app reachable from the internet.
 */
@Component
class SignInGuard implements HandlerInterceptor, WebMvcConfigurer {

    private final SessionTokenStore tokenStore;

    SignInGuard(SessionTokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (tokenStore.current().isEmpty()) {
            throw new NotSignedInException();
        }
        return true;
    }
}
