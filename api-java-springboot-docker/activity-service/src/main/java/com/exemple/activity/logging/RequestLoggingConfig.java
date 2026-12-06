package com.exemple.activity.logging;

import com.exemple.activity.audit.AuditRoute;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Configura a inclusão da rota da requisição no contexto dos logs do Spring MVC. */
@Configuration
public class RequestLoggingConfig implements WebMvcConfigurer {

    /** Registra o interceptor de rota no Spring MVC. */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // O interceptor atua depois que o MVC identifica o handler da requisição.
        registry.addInterceptor(new HandlerInterceptor() {
            /** Atualiza a rota no MDC antes da execução do handler e permite a requisição. */
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                MDC.put("httpRoute", AuditRoute.fromRequest(request));
                return true;
            }
        });
    }
}
