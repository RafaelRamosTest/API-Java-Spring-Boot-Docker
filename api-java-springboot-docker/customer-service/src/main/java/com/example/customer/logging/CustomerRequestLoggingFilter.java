package com.example.customer.logging;

import com.example.customer.audit.CustomerAudit;
import com.example.customer.audit.CustomerAuditContext;
import com.mongodb.MongoException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/** Registra e audita requisições de clientes sem incluir URLs com dados pessoais ou corpos. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CustomerRequestLoggingFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(CustomerRequestLoggingFilter.class);
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");
    private static final String UNKNOWN_ROUTE = "/customers/[unknown]";
    private final CustomerAudit audit;

    /** Recebe o serviço que armazena a auditoria HTTP. */
    public CustomerRequestLoggingFilter(CustomerAudit audit) {
        this.audit = audit;
    }

    /** Restringe o filtro às rotas de clientes para não auditar outras partes da aplicação. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals("/customers") && !path.startsWith("/customers/");
    }

    /** Mede a requisição e registra seu resultado mesmo quando o processamento falha. */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long startNanos = System.nanoTime();
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String route = pattern instanceof String value && value.startsWith("/customers")
                    ? value : fallbackRoute(request);
            String method = METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER";
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            if (completed) {
                log.info("HTTP customer request completed method={} route={} status={} durationMs={}",
                        method, route, response.getStatus(), durationMs);
            } else {
                log.error("HTTP customer request failed before completion method={} route={} durationMs={}",
                        method, route, durationMs);
            }
            Integer statusCode = completed ? response.getStatus() : null;
            boolean failed = statusCode == null || statusCode >= 400;
            Object userId = request.getAttribute(CustomerAuditContext.USER_ID);
            Object operationId = request.getAttribute(CustomerAuditContext.OPERATION_ID);
            var record = new CustomerAudit.HttpAuditRecord(UUID.randomUUID().toString(),
                    completed ? "HTTP_RESPONSE" : "HTTP_FAILURE",
                    eventType(method, route), userId instanceof String value ? value : null, Instant.now(),
                    method + " " + route, statusCode, failed ? "ERROR" : "SUCCESS",
                    failed ? "Falha na operação" : null,
                    operationId instanceof UUID value ? value.toString() : null);
            try {
                audit.recordHttp(record);
            } catch (DataAccessException | MongoException ex) {
                log.warn("Customer HTTP audit unavailable; request result was not changed");
            }
        }
    }

    /** Usa apenas rotas seguras conhecidas quando não há padrão de controller disponível. */
    private static String fallbackRoute(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return switch (path) {
            case "/customers", "/customers/consultas" -> path;
            default -> UNKNOWN_ROUTE;
        };
    }

    /** Classifica o evento para facilitar a consulta posterior à auditoria. */
    private static String eventType(String method, String route) {
        if ("GET".equals(method) || "HEAD".equals(method) || "/customers/consultas".equals(route)) {
            return "READ";
        }
        if ("POST".equals(method) && "/customers".equals(route)) {
            return "CREATE";
        }
        if ("PUT".equals(method) && "/customers/{id}".equals(route)) {
            return "UPDATE";
        }
        return "UNKNOWN";
    }
}
