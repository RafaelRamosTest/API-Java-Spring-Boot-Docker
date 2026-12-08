package com.exemple.activity.config;

import com.exemple.activity.exception.SecurityErrorHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.ObjectPostProcessor;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

/** Configura a autenticação JWT e as regras de acesso HTTP e por método do Spring Security. */
@Configuration
@EnableMethodSecurity // Ativa as anotações de segurança em métodos.
public class SecurityConfig {

    /** Libera token, documentação e saúde; exige permissão específica para métricas. */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityErrorHandler securityErrors,
                                                   @Value("${auth0.audience}") String audience) throws Exception {
        http
                // 1. Desabilita a proteção CSRF para esta API.
                .csrf(csrf -> csrf.disable())

                // 2. Configura as regras de autorização
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/auth/token").permitAll() // Libera totalmente esta rota
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/metrics", "/actuator/metrics/**").access((authentication, context) -> {
                            var principal = authentication.get();
                            return new AuthorizationDecision(!audience.isBlank()
                                    && principal instanceof JwtAuthenticationToken jwt && jwt.isAuthenticated()
                                    && jwt.getToken().getAudience() != null
                                    && jwt.getToken().getAudience().contains(audience)
                                    && jwt.getAuthorities().stream()
                                            .anyMatch(authority -> authority.getAuthority().equals("SCOPE_monitoring")));
                        })
                        .anyRequest().authenticated()              // Protege todo o resto
                )

                // 3. Configura o tratamento de erros e o Resource Server.
                .exceptionHandling(errors -> errors.authenticationEntryPoint(securityErrors)
                        .accessDeniedHandler(securityErrors))
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(securityErrors).accessDeniedHandler(securityErrors)
                        .withObjectPostProcessor(new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                            /** Encaminha falhas do filtro de token ao tratamento de segurança da aplicação. */
                            @Override
                            public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
                                // Aplica o mesmo tratamento a falhas ocorridas no próprio filtro bearer.
                                filter.setAuthenticationFailureHandler(securityErrors::commence);
                                return filter;
                            }
                        }));
        // jwt(withDefaults()) usa o decoder configurado pelas propriedades do Spring Boot

        return http.build();
    }
}

/*@Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // 1. Desabilita o CSRF (essencial para APIs que recebem POST sem sessão de navegador)
                .csrf(csrf -> csrf.disable())

                // 2. Configura as regras de autorização
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/auth/token").permitAll() // Libera totalmente esta rota
                        .anyRequest().authenticated()              // Protege todo o resto
                )

                // 3. Configura o Resource Server apenas para as rotas que NÃO são permitidas
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.decoder(jwtDecoder()))
                );

        return http.build();
    }*/

// Criando o Bean do JwtDecoder manualmente apontando para o seu Auth0
    /*@Bean
    public JwtDecoder jwtDecoder() {
        return JwtDecoders.fromIssuerLocation("https://dev-y3883jpsf8nhsfif.us.auth0.com/");
    }*/