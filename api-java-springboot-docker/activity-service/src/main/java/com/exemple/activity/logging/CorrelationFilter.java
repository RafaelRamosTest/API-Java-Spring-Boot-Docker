package com.exemple.activity.logging;

import com.exemple.activity.audit.AuditRoute;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/** Adiciona correlação e contexto HTTP ao MDC durante o processamento de cada requisição. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CorrelationFilter.class);
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    /** Define o contexto e o cabeçalho de resposta, registra o resultado e restaura o MDC anterior. */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Guarda o contexto anterior da thread para evitar vazamento entre requisições.
        Map<String, String> previous = MDC.getCopyOfContextMap();
        boolean completed = false;
        try {
            // Valida ou cria a correlação e a devolve no cabeçalho da resposta.
            MDC.put(CorrelationContext.MDC_KEY, CorrelationContext.validOrNew(request.getHeader(CorrelationContext.HEADER)));
            MDC.put("httpMethod", METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER");
            MDC.put("httpRoute", "[unknown]");
            response.setHeader(CorrelationContext.HEADER, MDC.get(CorrelationContext.MDC_KEY));
            chain.doFilter(request, response);
            completed = true;
        } finally {
            // Após a cadeia, a rota resolvida pelo MVC e o resultado já podem ser registrados.
            MDC.put("httpRoute", AuditRoute.fromRequest(request));
            if (completed) {
                log.atInfo().addKeyValue("httpStatus", response.getStatus()).log("HTTP request completed");
            } else {
                log.atError().log("HTTP request failed before completion");
            }
            // Restaura o MDC mesmo se outro filtro ou o processamento lançar uma exceção.
            if (previous == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previous);
            }
        }
    }
}
