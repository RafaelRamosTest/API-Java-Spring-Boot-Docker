package com.example.customer.logging;

import com.example.customer.audit.CustomerAudit;
import com.example.customer.audit.CustomerAuditContext;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.ServletException;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CustomerRequestLoggingFilterTest {
    private final CustomerAudit audit = mock(CustomerAudit.class);
    private final CustomerRequestLoggingFilter filter = new CustomerRequestLoggingFilter(audit);
    private final Logger logger = (Logger) LoggerFactory.getLogger(CustomerRequestLoggingFilter.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    void logsOnlySafeRouteMethodStatusAndDuration() throws Exception {
        var request = new MockHttpServletRequest("PUT", "/customers/12345678901");
        request.setQueryString("cpf=12345678901");
        request.addHeader("Authorization", "Bearer secret-token");
        request.setContent("private body".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        request.setAttribute(CustomerAuditContext.USER_ID, "authenticated-user");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/customers/{id}");
            ((MockHttpServletResponse) res).setStatus(400);
        });

        assertEquals(1, appender.list.size());
        String message = appender.list.get(0).getFormattedMessage();
        assertTrue(message.contains("method=PUT route=/customers/{id} status=400 durationMs="));
        assertFalse(message.contains("12345678901"));
        assertFalse(message.contains("secret-token"));
        assertFalse(message.contains("private body"));
        verify(audit).recordHttp(argThat(record -> record.eventType().equals("UPDATE")
                && record.userId().equals("authenticated-user") && record.statusCode() == 400
                && record.status().equals("ERROR") && record.errorMessage().equals("Falha na operação")
                && record.route().equals("PUT /customers/{id}")));
    }

    @Test
    void logsRejectedRequestsWithoutExposingUnresolvedPath() throws Exception {
        var request = new MockHttpServletRequest("GET", "/customers/private-value");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(401));

        assertEquals(1, appender.list.size());
        String message = appender.list.get(0).getFormattedMessage();
        assertTrue(message.contains("route=/customers/[unknown] status=401"));
        assertFalse(message.contains("private-value"));
    }

    @Test
    void logsUnhandledFailuresAndPropagatesThem() {
        var request = new MockHttpServletRequest("POST", "/customers");
        var response = new MockHttpServletResponse();

        assertThrows(ServletException.class, () -> filter.doFilter(request, response, (req, res) -> {
            throw new ServletException("sensitive exception");
        }));

        assertEquals(1, appender.list.size());
        assertEquals(Level.ERROR, appender.list.get(0).getLevel());
        assertFalse(appender.list.get(0).getFormattedMessage().contains("sensitive exception"));
        verify(audit).recordHttp(argThat(record -> record.recordType().equals("HTTP_FAILURE")
                && record.statusCode() == null && record.status().equals("ERROR")));
    }

    @Test
    void ignoresOtherEndpoints() throws ServletException, IOException {
        var request = new MockHttpServletRequest("GET", "/actuator/health");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {});
        assertTrue(appender.list.isEmpty());
        verifyNoInteractions(audit);
    }

    @Test
    void mongoFailureDoesNotChangeHttpResponse() throws Exception {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("offline"))
                .when(audit).recordHttp(any());
        var request = new MockHttpServletRequest("GET", "/customers");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/customers");
            ((MockHttpServletResponse) res).setStatus(200);
        });
        assertEquals(200, response.getStatus());
        verify(audit).recordHttp(any());
    }
}
