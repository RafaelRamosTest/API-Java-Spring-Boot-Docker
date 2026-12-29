package com.exemple.activity.config;

import com.exemple.activity.controller.ActivityController;
import com.exemple.activity.controller.AuthController;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.logging.CorrelationContext;
import com.exemple.activity.logging.CorrelationFilter;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.Auth0ClientService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Testa a simulação de erros HTTP com MockMvc e serviços simulados pelo Mockito. */
@WebMvcTest(controllers = {ActivityController.class, AuthController.class},
        properties = {"AUTH0_DOMAIN=auth.example.com", "AUTH0_AUDIENCE=activity-api",
                "app.mock-error.enabled=true", "server.address=127.0.0.1"})
@Import({SecurityConfig.class, SecurityErrorHandler.class, CorrelationFilter.class, DevErrorSimulationConfig.class})
@ActiveProfiles("local")
class DevErrorSimulationTest {
    private static final String ID = "e34662d3-52b0-4c0a-b534-52355426fa90";
    private static final String BODY = "{\"title\":\"Atividade\",\"completed\":false}";
    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder decoder;
    @MockBean private ActivityService service;
    @MockBean private Auth0ClientService authService;
    @MockBean private ActivityProducer producer;

    /** Configura a decodificação simulada de um JWT válido para os testes autenticados. */
    @BeforeEach
    void setUp() {
        // lenient permite reutilizar este JWT mesmo quando o teste não chama o decoder.
        lenient().when(decoder.decode("valid")).thenReturn(Jwt.withTokenValue("valid")
                .header("alg", "RS256").subject("user-1").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60)).build());
    }

    /** Verifica erros 500 e 503 nas rotas da API sem chamar serviços, com correlação e auditoria. */
    @Test
    void simulated500And503ApplyToEveryApiWithoutCallingServices() throws Exception {
        // Combina cada rota e método com os dois códigos de erro suportados.
        String[] paths = {"/activities", "/activities/all", "/activities/id-1",
                "/activities/create", "/activities/update/id-1", "/auth/token"};
        HttpMethod[] methods = {HttpMethod.GET, HttpMethod.GET, HttpMethod.GET,
                HttpMethod.POST, HttpMethod.PUT, HttpMethod.POST};
        for (int i = 0; i < paths.length; i++) {
            for (String code : new String[]{"500", "503"}) {
                mvc.perform(request(methods[i], paths[i]).header("Authorization", "Bearer valid")
                                .header(CorrelationContext.HEADER, ID).header("X-Mock-Error", code)
                                .contentType(MediaType.APPLICATION_JSON).content(BODY))
                        .andExpect(status().is(Integer.parseInt(code)))
                        .andExpect(jsonPath("$.status").value(Integer.parseInt(code)))
                        .andExpect(jsonPath("$.correlationId").value(ID))
                        .andExpect(content().string(not(containsString("Simulated"))));
            }
        }
        // A simulação interrompe os serviços, mas publica uma auditoria por requisição.
        verifyNoInteractions(service, authService);
        verify(producer, times(12)).publishActivity(any(), anyString());
    }

    /** Verifica que a leitura funciona normalmente sem o cabeçalho de simulação. */
    @Test
    void withoutHeaderNormalReadRuns() throws Exception {
        // A lista simulada deve ser retornada pelo fluxo normal sem o cabeçalho especial.
        when(service.listAllActivitiesInternal(eq("user-1"), anyString(), eq(0)))
                .thenReturn(new com.exemple.activity.dto.ActivityListResponse(0, java.util.List.of(), 0, 10, 0, 0));
        mvc.perform(get("/activities/all").header("Authorization", "Bearer valid"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalActivities").value(0));
        verify(service).listAllActivitiesInternal(eq("user-1"), anyString(), eq(0));
    }

    /** Verifica que a rota pública de token também permite simular erro. */
    @Test
    void tokenEndpointRemainsPublicAndSimulatesError() throws Exception {
        // A rota pública retorna o erro configurado sem consultar o serviço de autenticação.
        mvc.perform(post("/auth/token").header("X-Mock-Error", "503"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(authService);
    }

    /** Verifica que rotas desconhecidas não recebem o erro simulado. */
    @Test
    void unknownRouteDoesNotSimulateError() throws Exception {
        // Uma rota não mapeada mantém o 404 mesmo com o cabeçalho de simulação.
        mvc.perform(get("/unknown").header("Authorization", "Bearer valid")
                        .header("X-Mock-Error", "500"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(service, authService);
    }
    /** Verifica que a criação funciona normalmente sem o cabeçalho de simulação. */
    @Test
    void withoutHeaderNormalCreateRuns() throws Exception {
        // O mock confirma que o controlador delega a criação quando não há simulação.
        when(service.createActivity(any(), eq("user-1"), anyString()))
                .thenReturn(new com.exemple.activity.dto.ActivityOperationResponse("id-1", "accepted", "op"));
        mvc.perform(post("/activities/create").header("Authorization", "Bearer valid")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("id-1"));
        verify(service).createActivity(any(), eq("user-1"), anyString());
    }

    /** Verifica que valores inválidos ou repetidos no cabeçalho retornam 400. */
    @Test
    void invalidAndRepeatedHeadersReturn400() throws Exception {
        // Testa tanto um valor desconhecido quanto múltiplos valores no cabeçalho.
        mvc.perform(post("/activities/create").header("Authorization", "Bearer valid")
                        .header("X-Mock-Error", "other").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        mvc.perform(post("/activities/create").header("Authorization", "Bearer valid")
                        .header("X-Mock-Error", "500", "503").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    /** Verifica que a simulação não dispensa autenticação nas rotas protegidas. */
    @Test
    void authenticationStillRequired() throws Exception {
        // A segurança deve rejeitar a requisição antes da simulação e da auditoria.
        mvc.perform(post("/activities/create").header("X-Mock-Error", "500")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service, producer);
    }
}
