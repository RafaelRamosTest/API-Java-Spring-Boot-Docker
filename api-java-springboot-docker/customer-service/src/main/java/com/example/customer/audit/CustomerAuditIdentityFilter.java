package com.example.customer.audit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/** Disponibiliza à auditoria a identidade obtida após a autenticação JWT. */
public class CustomerAuditIdentityFilter extends OncePerRequestFilter {
    /** Copia o subject autenticado para a requisição e continua a cadeia de filtros. */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwt && jwt.isAuthenticated()) {
            request.setAttribute(CustomerAuditContext.USER_ID, jwt.getToken().getSubject());
        }
        chain.doFilter(request, response);
    }
}
