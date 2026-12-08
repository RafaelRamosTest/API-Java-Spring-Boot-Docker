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

/** Testa propagação de correlação e proteção de dados nos logs HTTP, Kafka e de auditoria. */
class CorrelationLoggingTest {

    private static final String ID = "e34662d3-52b0-4c0a-b534-52355426fa90";

    /** Limpa o contexto de logging para isolar os testes. */
    @AfterEach
    void clearContext() {
        MDC.clear();
    }

    /** Verifica propagação do cabeçalho válido e restauração do contexto anterior. */
    @Test
    void filterValidatesHeaderSetsResponseAndRestoresContext() throws Exception {
        // Preserva um valor anterior no MDC e fornece um cabeçalho de correlação válido.
        MDC.put("previous", "value");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/activities/secret");
        request.addHeader(CorrelationContext.HEADER, ID);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/activities/{id}");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new CorrelationFilter().doFilter(request, response, (req, res) -> {
            assertEquals(ID, MDC.get(CorrelationContext.MDC_KEY));
            assertEquals("GET", MDC.get("httpMethod"));
        });
        // Fora da cadeia, o filtro restaura o contexto anterior e devolve o ID na resposta.
        assertEquals(ID, response.getHeader(CorrelationContext.HEADER));
        assertNull(MDC.get(CorrelationContext.MDC_KEY));
        assertEquals("value", MDC.get("previous"));
    }

    /** Verifica substituição do ID inválido e limpeza do contexto mesmo quando ocorre exceção. */
    @Test
    void filterReplacesInvalidHeaderAndRestoresContextOnFailure() throws Exception {
        // Um cabeçalho inválido e uma exceção na cadeia exercitam geração e limpeza do ID.
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/token");
        request.addHeader(CorrelationContext.HEADER, "secret\ninvalid");
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThrows(IllegalStateException.class, () -> new CorrelationFilter().doFilter(
                request, response, (req, res) -> { throw new IllegalStateException("secret"); }));
        assertDoesNotThrow(() -> UUID.fromString(response.getHeader(CorrelationContext.HEADER)));
        assertNull(MDC.get(CorrelationContext.MDC_KEY));
    }

    /** Verifica correlação por registro Kafka e restauração do contexto entre mensagens. */
    @Test
    void interceptorPropagatesHeaderAndClearsContextForNextRecord() {
        // O interceptor substitui temporariamente o MDC pelo cabeçalho da primeira mensagem.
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

        // Na mensagem seguinte, um cabeçalho inválido gera outro UUID e não vaza contexto.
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

    /** Verifica campos estruturados no log de console sem expor o ID privado da rota. */
    @Test
    void consolePatternContainsStructuredContextWithoutSensitiveDetails() throws Exception {
        // Captura o evento do filtro e formata-o com o padrão de console da aplicação.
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
            assertTrue(formatted.matches("(?s).*durationMs=\"\\d+\".*"));
            assertFalse(formatted.contains("private-id"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /** Verifica que falhas propagadas também registram duração sem expor a mensagem da exceção. */
    @Test
    void filterFailureLogsDurationAndRestoresContext() {
        Logger logger = (Logger) LoggerFactory.getLogger(CorrelationFilter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        MDC.put("previous", "value");
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/activities/private-id");
            request.addHeader(CorrelationContext.HEADER, ID);
            assertThrows(IllegalStateException.class, () -> new CorrelationFilter().doFilter(
                    request, new MockHttpServletResponse(),
                    (req, res) -> { throw new IllegalStateException("private-error"); }));
            ILoggingEvent event = appender.list.get(0);
            assertTrue(event.getKeyValuePairs().stream().anyMatch(pair -> pair.key.equals("durationMs")
                    && pair.value instanceof Long && (Long) pair.value >= 0));
            assertFalse(event.getFormattedMessage().contains("private-error"));
            assertNull(event.getThrowableProxy());
            assertEquals("value", MDC.get("previous"));
            assertNull(MDC.get(CorrelationContext.MDC_KEY));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /** Verifica que o log de erro de auditoria não inclui a mensagem da exceção. */
    @Test
    void auditErrorDoesNotLogExceptionMessage() {
        // Captura o log de auditoria para verificar o tipo sem mensagem ou stack trace sensível.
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
