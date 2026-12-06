package com.exemple.activity.config;

import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.InvalidMockErrorException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Collections;
import java.util.List;

/** Habilita, por propriedade, um interceptor para simular falhas nas rotas de controllers. */
@Configuration
@ConditionalOnProperty(name = "app.mock-error.enabled", havingValue = "true")
public class DevErrorSimulationConfig implements WebMvcConfigurer {

    /** Registra o interceptor de simulação no Spring MVC. */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            /** Interpreta X-Mock-Error antes do controller e lança a falha solicitada ou uma exceção de entrada inválida. */
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                // Limita a simulação aos métodos dos controllers da aplicação.
                if (!(handler instanceof HandlerMethod method)
                        || !method.getBeanType().getPackageName().equals("com.exemple.activity.controller")) {
                    return true;
                }
                // Sem cabeçalho, o fluxo segue normalmente; valores múltiplos são rejeitados.
                List<String> values = Collections.list(request.getHeaders("X-Mock-Error"));
                if (values.isEmpty()) {
                    return true;
                }
                if (values.size() != 1) {
                    throw new InvalidMockErrorException();
                }
                // As exceções são resolvidas pelo tratamento central de erros HTTP.
                switch (values.get(0)) {
                    case "500" -> throw new IllegalStateException("Simulated internal failure");
                    case "503" -> throw new DependencyUnavailableException("Simulated dependency failure", null);
                    default -> throw new InvalidMockErrorException();
                }
            }
        });
    }
}
