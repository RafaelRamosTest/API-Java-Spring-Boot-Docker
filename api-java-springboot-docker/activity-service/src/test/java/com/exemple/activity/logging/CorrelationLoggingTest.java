package com.exemple.activity.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.producer.ActivityProducer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CorrelationLoggingTest {

    private static final String ID = "e34662d3-52b0-4c0a-b534-52355426fa90";

    @AfterEach
    void clearContext() {
        MDC.clear();
    }

    @Test
    void filterValidatesHeaderSetsResponseAndRestoresContext() throws Exception {
        MDC.put("previous", "value");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/activities/secret");
        request.addHeader(CorrelationContext.HEADER, ID);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/activities/{id}");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new CorrelationFilter().doFilter(request, response, (req, res) -> {
            assertEquals(ID, MDC.get(CorrelationContext.MDC_KEY));
            assertEquals("GET", MDC.get("httpMethod"));
        });
        assertEquals(ID, response.getHeader(CorrelationContext.HEADER));
        assertNull(MDC.get(CorrelationContext.MDC_KEY));
        assertEquals("value", MDC.get("previous"));
    }

    @Test
    void filterReplacesInvalidHeaderAndRestoresContextOnFailure() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/token");
        request.addHeader(CorrelationContext.HEADER, "secret\ninvalid");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThrows(IllegalStateException.class, () -> new CorrelationFilter().doFilter(
                request, response, (req, res) -> { throw new IllegalStateException("secret"); }));
        assertDoesNotThrow(() -> UUID.fromString(response.getHeader(CorrelationContext.HEADER)));
        assertNull(MDC.get(CorrelationContext.MDC_KEY));
    }

    @Test
    void interceptorPropagatesHeaderAndClearsContextForNextRecord() {
        KafkaCorrelationInterceptor interceptor = new KafkaCorrelationInterceptor();
        ConsumerRecord<Object, Object> first = new ConsumerRecord<>("topic", 0, 0, null, "payload");
        first.headers().add(CorrelationContext.HEADER, ID.getBytes(StandardCharsets.US_ASCII));
        MDC.put("previous", "value");
        interceptor.intercept(first, null);
        assertEquals(ID, MDC.get(CorrelationContext.MDC_KEY));
        assertNull(MDC.get("previous"));
        interceptor.afterRecord(first, null);
        assertEquals("value", MDC.get("previous"));
        assertNull(MDC.get(CorrelationContext.MDC_KEY));

        ConsumerRecord<Object, Object> next = new ConsumerRecord<>("topic", 0, 1, null, "payload");
        next.headers().add(CorrelationContext.HEADER, "secret".getBytes(StandardCharsets.US_ASCII));
        interceptor.intercept(next, null);
        assertNotEquals(ID, MDC.get(CorrelationContext.MDC_KEY));
        assertDoesNotThrow(() -> UUID.fromString(MDC.get(CorrelationContext.MDC_KEY)));
        interceptor.failure(next, new IllegalStateException("secret"), null);
        interceptor.afterRecord(next, null);
        assertNull(MDC.get(CorrelationContext.MDC_KEY));
        assertEquals("value", MDC.get("previous"));
    }

    @Test
    void consolePatternContainsStructuredContextWithoutSensitiveDetails() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(CorrelationFilter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/activities/private-id");
            request.addHeader(CorrelationContext.HEADER, ID);
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/activities/{id}");
            new CorrelationFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> { });

            Properties properties = new Properties();
            try (var stream = getClass().getResourceAsStream("/application.properties")) {
                properties.load(stream);
            }
            PatternLayout layout = new PatternLayout();
            layout.setContext(logger.getLoggerContext());
            layout.setPattern(properties.getProperty("logging.pattern.console"));
            layout.start();
            String formatted = layout.doLayout(appender.list.get(0));
            assertTrue(formatted.contains("correlationId=" + ID));
            assertTrue(formatted.contains("method=GET"));
            assertTrue(formatted.contains("route=\"GET /activities/{id}\""));
            assertTrue(formatted.contains("httpStatus=\"200\""));
            assertFalse(formatted.contains("private-id"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void auditErrorDoesNotLogExceptionMessage() {
        Logger logger = (Logger) LoggerFactory.getLogger(AuditLogPublisher.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new AuditLogPublisher(mock(ActivityProducer.class))
                    .publishErrorLogCreate(new IllegalStateException("secret-token"), "user", "POST /activities/create", "id");
            ILoggingEvent event = appender.list.get(0);
            assertFalse(event.getFormattedMessage().contains("secret-token"));
            assertNull(event.getThrowableProxy());
            assertTrue(event.getKeyValuePairs().stream().anyMatch(pair ->
                    pair.key.equals("errorType") && pair.value.equals(IllegalStateException.class.getName())));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
