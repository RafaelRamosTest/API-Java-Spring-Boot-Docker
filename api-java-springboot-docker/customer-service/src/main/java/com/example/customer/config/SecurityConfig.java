package com.example.customer.config;

import com.example.customer.audit.CustomerAuditIdentityFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

/** Configura a API como resource server JWT sem sessão de usuário no servidor. */
@Configuration
public class SecurityConfig {
    /** Exige autenticação nas rotas de negócio e preserva o subject para auditoria após o filtro bearer. */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                             @Value("${AUTH0_AUDIENCE}") String audience) throws Exception {
        if (audience.isBlank()) {
            throw new IllegalArgumentException("AUTH0_AUDIENCE must not be blank");
        }
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth.jwt(Customizer.withDefaults()))
                .addFilterAfter(new CustomerAuditIdentityFilter(), BearerTokenAuthenticationFilter.class)
                .build();
    }
}
