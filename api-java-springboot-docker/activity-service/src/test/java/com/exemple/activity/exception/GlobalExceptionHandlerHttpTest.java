package com.exemple.activity.exception;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.logging.CorrelationContext;
import com.exemple.activity.producer.ActivityProducer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.Properties;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Testa respostas HTTP, auditoria e logs do tratamento global de exceções com MockMvc e Mockito. */
class GlobalExceptionHandlerHttpTest {

    private static final String CORRELATION_ID = "cbd81150-8757-4489-a795-a332224b70b4";
    private static final String SECRET = "sensitive-private-value";

    private final ActivityProducer producer = mock(ActivityProducer.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private MockMvc mvc;

    /** Monta o MockMvc com controlador de teste, handler e filtro de contexto de correlação. */
    @BeforeEach
    void setUp() {
        // Monta apenas a camada MVC necessária e injeta o handler com produtor simulado.
        mvc = MockMvcBuilders.standaloneSetup(new ErrorController())
                .setControllerAdvice(new GlobalExceptionHandler(producer, mapper))
                .addFilters(new OncePerRequestFilter() {
                    /** Insere o ID de correlação no MDC durante a requisição e restaura o contexto anterior. */
                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        // Salva o MDC para que o ID da requisição não contamine outros testes.
                        Map<String, String> previous = MDC.getCopyOfContextMap();
                        try {
                            MDC.put(CorrelationContext.MDC_KEY, request.getHeader(CorrelationContext.HEADER));
                            chain.doFilter(request, response);
                        } finally {
                            if (previous == null) {
                                MDC.clear();
                            } else {
                                MDC.setContextMap(previous);
                            }
                        }
                    }
                })
                .build();
    }

    /** Verifica erro 400 de validação sem divulgar o valor rejeitado. */
    @Test
    void invalidArgumentReturns400WithoutRejectedValue() throws Exception {
        // Envia um valor maior que o permitido e confere o formato seguro comum.
        assertError(mvc.perform(post("/errors/body").header(CorrelationContext.HEADER, CORRELATION_ID)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"" + SECRET + "\"}")),
                400, "Erro de validação", "Os dados informados são inválidos.");
    }

    /** Verifica erro 400 para JSON inválido sem divulgar o corpo enviado. */
    @Test
    void malformedJsonReturns400WithoutRequestBody() throws Exception {
        // O JSON incompleto contém um segredo que não deve aparecer na resposta.
        assertError(mvc.perform(post("/errors/body").header(CorrelationContext.HEADER, CORRELATION_ID)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"" + SECRET + "\":")),
                400, "Requisição inválida", "O corpo da requisição é inválido ou está ausente.");
    }

    /** Verifica a resposta 404 para atividade inexistente. */
    @Test
    void missingResourceReturns404() throws Exception {
        // A rota auxiliar lança a exceção que o handler traduz para 404.
        assertError(mvc.perform(get("/errors/missing").header(CorrelationContext.HEADER, CORRELATION_ID)),
                404, "Atividade não encontrada", "A atividade solicitada não foi encontrada.");
    }

    /** Verifica resposta 503 sem expor exceção ou causa da falha de dependência. */
    @Test
    void unavailableDependencyReturns503WithoutExceptionOrCause() throws Exception {
        // A causa interna não deve ser exposta ao cliente na resposta de dependência.
        assertError(mvc.perform(get("/errors/dependency").header(CorrelationContext.HEADER, CORRELATION_ID)),
                503, "Serviço indisponível",
                "Não foi possível concluir a operação porque um serviço está indisponível.");
    }

    /** Verifica resposta 500 segura, detalhes no log interno e ausência de segredo na auditoria. */
    @Test
    void unexpectedErrorReturns500WithoutExceptionOrCause() throws Exception {
        // Captura logs em memória para comparar o diagnóstico interno com a resposta pública.
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertError(mvc.perform(get("/errors/unexpected").header(CorrelationContext.HEADER, CORRELATION_ID)),
                    500, "Erro interno no servidor", "Não foi possível concluir a operação.");
            ILoggingEvent event = appender.list.stream()
                    .filter(entry -> entry.getFormattedMessage().equals("HTTP request failed"))
                    .findFirst().orElseThrow();
            assertNotNull(event.getThrowableProxy());
            assertEquals(SECRET, event.getThrowableProxy().getMessage());
            assertNotNull(event.getThrowableProxy().getCause());
            assertEquals(SECRET, event.getThrowableProxy().getCause().getMessage());
            assertTrue(event.getMDCPropertyMap().containsValue(CORRELATION_ID));

            // Aplica o padrão de console real e confirma que a auditoria não contém o segredo.
            Properties properties = new Properties();
            try (var stream = getClass().getResourceAsStream("/application.properties")) {
                properties.load(stream);
            }
            PatternLayout layout = new PatternLayout();
            layout.setContext(logger.getLoggerContext());
            layout.setPattern(properties.getProperty("logging.pattern.console"));
            layout.start();
            try {
                assertTrue(layout.doLayout(event).contains(SECRET));
            } finally {
                layout.stop();
            }
            ArgumentCaptor<String> audit = ArgumentCaptor.forClass(String.class);
            verify(producer).publishActivity(eq(KafkaConfigEnum.LOGS), audit.capture());
            assertFalse(audit.getValue().contains(SECRET));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /** Verifica que falha na publicação da auditoria é registrada sem substituir a resposta original. */
    @Test
    void auditPublicationFailureDoesNotReplaceOriginalResponse() throws Exception {
        // O produtor falha na auditoria; o handler ainda deve devolver o erro original.
        doThrow(new IllegalStateException(SECRET)).when(producer).publishActivity(eq(KafkaConfigEnum.LOGS), anyString());
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertError(mvc.perform(get("/errors/unexpected").header(CorrelationContext.HEADER, CORRELATION_ID)),
                    500, "Erro interno no servidor", "Não foi possível concluir a operação.");
            verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), anyString());
            assertAuditFailureLogged(appender, 500, IllegalStateException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /** Verifica que falha ao construir a auditoria preserva a resposta 404 e é registrada. */
    @Test
    void auditConstructionFailureDoesNotReplaceOriginalResponse() {
        // Uma requisição simulada falha ao fornecer o método usado na construção da auditoria.
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenThrow(new IllegalStateException(SECRET));
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<Object> response = new GlobalExceptionHandler(producer, mapper)
                    .handleNotFound(new ResourceNotFoundException(), request);
            assertEquals(404, response.getStatusCode().value());
            assertEquals("A atividade solicitada não foi encontrada.", ((ApiError) response.getBody()).message());
            verifyNoInteractions(producer);
            assertAuditFailureLogged(appender, 404, IllegalStateException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /** Verifica que falha na serialização da auditoria preserva a resposta 404 e é registrada. */
    @Test
    void auditSerializationFailureDoesNotReplaceOriginalResponse() throws Exception {
        // O mapper simulado falha na serialização antes de qualquer publicação Kafka.
        ObjectMapper failingMapper = mock(ObjectMapper.class);
        when(failingMapper.writeValueAsString(any())).thenThrow(new JsonMappingException(null, SECRET));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("GET");
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<Object> response = new GlobalExceptionHandler(producer, failingMapper)
                    .handleNotFound(new ResourceNotFoundException(), request);
            assertEquals(404, response.getStatusCode().value());
            assertEquals("A atividade solicitada não foi encontrada.", ((ApiError) response.getBody()).message());
            verifyNoInteractions(producer);
            assertAuditFailureLogged(appender, 404, JsonMappingException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    /** Confere o log de falha de auditoria, seu status e tipo de erro sem detalhes sensíveis. */
    private void assertAuditFailureLogged(ListAppender<ILoggingEvent> appender, int statusCode,
                                          Class<? extends Exception> errorType) {
        // Busca o evento de falha e compara seus campos estruturados sem divulgar o segredo.
        ILoggingEvent event = appender.list.stream()
                .filter(entry -> entry.getFormattedMessage().equals("Failed to publish exception audit"))
                .findFirst().orElseThrow();
        assertEquals(Level.ERROR, event.getLevel());
        assertTrue(event.getKeyValuePairs().stream().anyMatch(pair ->
                pair.key.equals("httpStatus") && pair.value.equals(statusCode)));
        assertTrue(event.getKeyValuePairs().stream().anyMatch(pair ->
                pair.key.equals("errorType") && pair.value.equals(errorType.getName())));
        assertFalse(event.getFormattedMessage().contains(SECRET));
    }

    /** Verifica resposta 405 e cabeçalho com o método permitido. */
    @Test
    void unsupportedMethodReturns405AndAllowHeader() throws Exception {
        // PUT não é aceito na rota POST; além do corpo, verifica o cabeçalho Allow.
        ResultActions result = mvc.perform(put("/errors/body").header(CorrelationContext.HEADER, CORRELATION_ID));
        result.andExpect(header().string("Allow", containsString("POST")));
        assertError(result, 405, "Método não permitido", "O método HTTP não é permitido para este recurso.");
    }

    /** Verifica resposta 415 e cabeçalho com o tipo de conteúdo aceito. */
    @Test
    void unsupportedContentTypeReturns415AndAcceptHeader() throws Exception {
        // Texto simples não satisfaz o JSON exigido pela rota; verifica também Accept.
        ResultActions result = mvc.perform(post("/errors/body").header(CorrelationContext.HEADER, CORRELATION_ID)
                .contentType(MediaType.TEXT_PLAIN).content(SECRET));
        result.andExpect(header().string("Accept", containsString("application/json")));
        assertError(result, 415, "Tipo de conteúdo não suportado",
                "O tipo de conteúdo da requisição não é suportado.");
    }

    /** Verifica resposta 404 segura para rota desconhecida. */
    @Test
    void unknownRouteReturns404() throws Exception {
        // O caminho não mapeado inclui um segredo que deve ficar fora da resposta.
        assertError(mvc.perform(get("/errors/" + SECRET).header(CorrelationContext.HEADER, CORRELATION_ID)),
                404, "Recurso não encontrado", "O recurso solicitado não foi encontrado.");
    }

    /** Confere o formato, a correlação e a ausência de detalhes sensíveis em uma resposta de erro. */
    private void assertError(ResultActions result, int statusCode, String error, String message) throws Exception {
        // Centraliza a verificação do contrato JSON e da ausência de detalhes internos.
        String body = result.andExpect(status().is(statusCode))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(statusCode))
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.correlationId").value(CORRELATION_ID))
                .andExpect(content().string(not(containsString(SECRET))))
                .andExpect(content().string(not(containsString("Exception"))))
                .andReturn().getResponse().getContentAsString();
        // Garante que não haja campos extras além dos quatro esperados.
        assertEquals(4, mapper.readTree(body).size());
    }

    /** Expõe rotas auxiliares que provocam os erros exercitados pelo MockMvc. */
    @RestController
    static class ErrorController {
        /** Recebe corpo validado para exercitar erros de entrada e conteúdo. */
        @PostMapping(value = "/errors/body", consumes = MediaType.APPLICATION_JSON_VALUE)
        void body(@Valid @RequestBody TestBody body) {
        }

        /** Provoca uma exceção de recurso não encontrado. */
        @GetMapping("/errors/missing")
        void missing() {
            throw new ResourceNotFoundException();
        }

        /** Provoca uma falha de dependência com detalhes sensíveis de exemplo. */
        @GetMapping("/errors/dependency")
        void dependency() {
            throw new DependencyUnavailableException(SECRET, new IllegalStateException(SECRET));
        }

        /** Provoca uma falha inesperada com causa para testar resposta e logging. */
        @GetMapping("/errors/unexpected")
        void unexpected() {
            throw new IllegalStateException(SECRET, new RuntimeException(SECRET));
        }
    }

    /** Representa o corpo de teste cujo valor tem tamanho máximo validado. */
    record TestBody(@Size(max = 3) String value) {
    }
}
