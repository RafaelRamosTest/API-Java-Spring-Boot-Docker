package com.exemple.activity.contract;

import com.exemple.activity.config.SecurityConfig;
import com.exemple.activity.controller.ActivityController;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityListResponse;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.dto.ActivityResponseInternal;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.GlobalExceptionHandler;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.logging.CorrelationContext;
import com.exemple.activity.logging.CorrelationFilter;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.service.ActivityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Verifica o contrato HTTP público do provedor, usando respostas fixas para as dependências.
 * Os exemplos JSON são independentes da serialização dos DTOs da aplicação.
 */
@WebMvcTest(controllers = {ActivityController.class, com.exemple.activity.controller.OperationController.class},
        properties = {"AUTH0_DOMAIN=auth.example.com", "AUTH0_AUDIENCE=activity-api",
                "app.mock-error.enabled=false"})
@Import({SecurityConfig.class, SecurityErrorHandler.class, GlobalExceptionHandler.class, CorrelationFilter.class})
class ActivityApiContractTest {

    private static final String CORRELATION_ID = "e34662d3-52b0-4c0a-b534-52355426fa90";
    private static final String AUTHORIZATION = "Bearer contract-token";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @MockBean private JwtDecoder decoder;
    @MockBean private ActivityService service;
    @MockBean private ActivityProducer producer;
    @MockBean private com.exemple.activity.service.OperationTrackingService tracking;

    @Test
    void operationLookupRequiresAuthenticationAndUsesSubject() throws Exception {
        mvc.perform(get("/operations/op")).andExpect(status().isUnauthorized());
        var now = Instant.parse("2025-01-01T10:00:00Z");
        when(tracking.find("op", "user-1")).thenReturn(new com.exemple.activity.model.ActivityOperation(
                "op", "user-1", "42", "UPDATE",
                com.exemple.activity.model.ActivityOperation.Status.UNCERTAIN, now, now));
        mvc.perform(get("/operations/op").header("Authorization", AUTHORIZATION))
                .andExpect(status().isOk()).andExpect(jsonPath("$.operationId").value("op"))
                .andExpect(jsonPath("$.activityId").value("42"))
                .andExpect(jsonPath("$.status").value("UNCERTAIN"))
                .andExpect(jsonPath("$.userId").doesNotExist());
        when(tracking.find("op", "user-1")).thenReturn(new com.exemple.activity.model.ActivityOperation(
                "op", "user-1", "42", "UPDATE",
                com.exemple.activity.model.ActivityOperation.Status.PROCESSING_FAILED, now, now));
        mvc.perform(get("/operations/op").header("Authorization", AUTHORIZATION))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSING_FAILED"))
                .andExpect(jsonPath("$.userId").doesNotExist());
        when(tracking.find("other-op", "user-1")).thenThrow(new ResourceNotFoundException());
        mvc.perform(get("/operations/other-op").header("Authorization", AUTHORIZATION))
                .andExpect(status().isNotFound());
        verify(tracking).find("other-op", "user-1");
    }

    @Test
    void kafkaConfirmationFailureHasOperationIdInStandardError() throws Exception {
        when(service.createActivity(any(), eq("user-1"), anyString()))
                .thenThrow(new com.exemple.activity.exception.KafkaConfirmationException(
                        "op-timeout", "42", new RuntimeException("private")));
        mvc.perform(post("/activities/create").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Exemplo\",\"completed\":false}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.operationId").value("op-timeout"))
                .andExpect(jsonPath("$.correlationId").value(CORRELATION_ID))
                .andExpect(content().string(not(containsString("private"))));
    }

    /** Simula um token válido; a camada HTTP e suas regras de segurança continuam reais. */
    @BeforeEach
    void authenticate() {
        Jwt jwt = Jwt.withTokenValue("contract-token").header("alg", "RS256").subject("user-1")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        when(decoder.decode("contract-token")).thenReturn(jwt);
    }

    /** As rotas de atividades exigem autenticação e retornam erro JSON com correlação. */
    @Test
    void unauthenticatedRequestReturnsBearerChallenge() throws Exception {
        ResultActions result = mvc.perform(get("/activities/all").header(CorrelationContext.HEADER, CORRELATION_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("Bearer")));
        assertError(result, 401, "Não autenticado", "Autenticação necessária ou inválida.");
        verifyNoInteractions(service);
    }

    /** A lista externa mantém os nomes e tipos de seus campos públicos. */
    @Test
    void externalActivitiesResponse() throws Exception {
        when(service.listAllActivitiesExternal(eq("user-1"), anyString()))
                .thenReturn(List.of(ActivityResponseExternal.builder().id("1").title("Exemplo")
                        .dueDate("2025-01-01T10:00:00Z").completed(false).build()));

        mvc.perform(get("/activities").header("Authorization", AUTHORIZATION))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        [{"id":"1","title":"Exemplo","dueDate":"2025-01-01T10:00:00Z","completed":false}]
                        """, true));
    }

    /** A listagem interna inclui atividades, página atual e metadados de paginação. */
    @Test
    void paginatedActivitiesResponse() throws Exception {
        ActivityResponseInternal activity = ActivityResponseInternal.builder().id("42").title("Exemplo")
                .completed(true).createDate(Instant.parse("2025-01-01T10:00:00Z"))
                .updateDate(Instant.parse("2025-01-02T10:00:00Z")).build();
        when(service.listAllActivitiesInternal(eq("user-1"), anyString(), eq(2)))
                .thenReturn(new ActivityListResponse(1, List.of(activity), 2, 10, 3, 21));

        mvc.perform(get("/activities/all").param("page", "2").header("Authorization", AUTHORIZATION))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"totalActivities":1,"activities":[{"id":"42","title":"Exemplo","completed":true,
                        "createDate":"2025-01-01T10:00:00Z","updateDate":"2025-01-02T10:00:00Z"}],
                        "page":2,"size":10,"totalPages":3,"totalElements":21}
                        """, true));
    }

    /** A consulta por ID retorna o objeto interno e omite campos opcionais ausentes. */
    @Test
    void activityByIdResponse() throws Exception {
        when(service.getActivityById(eq("42"), eq("user-1"), anyString()))
                .thenReturn(ActivityResponseInternal.builder().id("42").title("Exemplo").completed(false).build());

        mvc.perform(get("/activities/42").header("Authorization", AUTHORIZATION))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("{\"id\":\"42\",\"title\":\"Exemplo\",\"completed\":false}", true));
    }

    /** A criação e a atualização retornam o ID e informam o processamento assíncrono. */
    @Test
    void writeOperationsReturnAcceptedOperationMessages() throws Exception {
        when(service.createActivity(any(), eq("user-1"), anyString()))
                .thenReturn(new com.exemple.activity.dto.ActivityOperationResponse("42", "Cadastro em andamento. Em alguns instantes ser\u00e1 conclu\u00eddo e poder\u00e1 consultar", "op-create"));
        when(service.updateActivity(eq("42"), any(), eq("user-1"), anyString()))
                .thenReturn(new com.exemple.activity.dto.ActivityOperationResponse("42",
                        "Atualização em andamento. Em alguns instantes será concluído e poderá consultar", "op-update"));

        mvc.perform(post("/activities/create").header("Authorization", AUTHORIZATION)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Exemplo\",\"completed\":false}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"id":"42","message":"Cadastro em andamento. Em alguns instantes será concluído e poderá consultar","operationId":"op-create"}
                        """, true));
        verify(service).createActivity(eq(new ActivityCreateRequest(null, "Exemplo", false)), eq("user-1"), anyString());

        mvc.perform(put("/activities/update/42").header("Authorization", AUTHORIZATION)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Alterado\",\"completed\":true}"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"id":"42","message":"Atualização em andamento. Em alguns instantes será concluído e poderá consultar","operationId":"op-update"}
                        """, true));
        verify(service).updateActivity(eq("42"),
                argThat(value -> value.getTitle().equals("Alterado") && Boolean.TRUE.equals(value.getCompleted())),
                eq("user-1"), anyString());
    }

    /** Dados inválidos e paginação inválida produzem erros HTTP 400 padronizados. */
    @Test
    void invalidRequestsReturnBadRequest() throws Exception {
        ResultActions invalidBody = mvc.perform(post("/activities/create").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"abc\",\"completed\":false}"))
                .andExpect(status().isBadRequest());
        assertError(invalidBody, 400, "Erro de validação", "Os dados informados são inválidos.");

        ResultActions invalidPage = mvc.perform(get("/activities/all").param("page", "-1")
                        .header("Authorization", AUTHORIZATION).header(CorrelationContext.HEADER, CORRELATION_ID))
                .andExpect(status().isBadRequest());
        assertError(invalidPage, 400, "Requisição inválida", "Não foi possível processar a requisição.");
        verifyNoInteractions(service);
    }

    /** Aceita os limites e letras acentuadas nas duas operações. */
    @ParameterizedTest
    @ValueSource(strings = {"abcde", "123456789012345", "Ação 123", "𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀𐐀"})
    void validTitlesAreAcceptedForCreateAndUpdate(String title) throws Exception {
        when(service.createActivity(any(), eq("user-1"), anyString()))
                .thenReturn(new com.exemple.activity.dto.ActivityOperationResponse("42", "accepted", "op-create"));
        String body = mapper.writeValueAsString(new ActivityCreateRequest(null, title, false));

        mvc.perform(post("/activities/create").header("Authorization", AUTHORIZATION)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(put("/activities/update/42").header("Authorization", AUTHORIZATION)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        verify(service).createActivity(any(), eq("user-1"), anyString());
        verify(service).updateActivity(eq("42"), any(), eq("user-1"), anyString());
    }

    /** Rejeita títulos fora dos limites ou contendo caracteres não permitidos. */
    @ParameterizedTest
    @ValueSource(strings = {"abcd", "1234567890123456", "Título!", "ação-1", "abc_d", "abc\ndef", "abc\tdef", "     "})
    void invalidTitlesAreRejectedForCreateAndUpdate(String title) throws Exception {
        String body = mapper.writeValueAsString(new ActivityCreateRequest(null, title, false));

        mvc.perform(post("/activities/create").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Erro de validação"));
        mvc.perform(put("/activities/update/42").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Erro de validação"));
        verifyNoInteractions(service);
    }

    /** O título continua obrigatório em ambas as operações. */
    @Test
    void missingTitleIsRejectedForCreateAndUpdate() throws Exception {
        String body = "{\"completed\":false}";
        mvc.perform(post("/activities/create").header("Authorization", AUTHORIZATION)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/activities/update/42").header("Authorization", AUTHORIZATION)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    /** Os erros de recurso, dependência e falha interna preservam seus contratos sem vazar detalhes. */
    @Test
    void failureResponsesAreStandardized() throws Exception {
        when(service.getActivityById(eq("missing"), eq("user-1"), anyString()))
                .thenThrow(new ResourceNotFoundException());
        when(service.listAllActivitiesExternal(eq("user-1"), anyString()))
                .thenThrow(new DependencyUnavailableException("private dependency", null));
        when(service.getActivityById(eq("failure"), eq("user-1"), anyString()))
                .thenThrow(new IllegalStateException("private diagnostic"));

        ResultActions missing = mvc.perform(get("/activities/missing").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)).andExpect(status().isNotFound());
        assertError(missing, 404, "Atividade não encontrada", "A atividade solicitada não foi encontrada.");

        ResultActions unavailable = mvc.perform(get("/activities").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)).andExpect(status().isServiceUnavailable())
                .andExpect(content().string(not(containsString("private dependency"))));
        assertError(unavailable, 503, "Serviço indisponível",
                "Não foi possível concluir a operação porque um serviço está indisponível.");

        ResultActions failure = mvc.perform(get("/activities/failure").header("Authorization", AUTHORIZATION)
                        .header(CorrelationContext.HEADER, CORRELATION_ID)).andExpect(status().isInternalServerError())
                .andExpect(content().string(not(containsString("private diagnostic"))));
        assertError(failure, 500, "Erro interno no servidor", "Não foi possível concluir a operação.");
    }

    /** Confere o formato comum das respostas de erro e o cabeçalho de correlação. */
    private void assertError(ResultActions result, int status, String error, String message) throws Exception {
        result.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string(CorrelationContext.HEADER, CORRELATION_ID))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.error").value(error))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.correlationId").value(CORRELATION_ID));
    }
}
