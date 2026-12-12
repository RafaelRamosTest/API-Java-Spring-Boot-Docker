package com.exemple.activity.controller;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.GlobalExceptionHandler;
import com.exemple.activity.logging.CorrelationContext;
import com.exemple.activity.logging.CorrelationFilter;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.ExternalActivityClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Base64;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Testa falhas HTTP e auditoria com MockMvc, serviço real e dependências simuladas. */
class ActivityFailureIntegrationTest {

    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final AuditLogPublisher audit = mock(AuditLogPublisher.class);
    private final ActivityEventPublisher events = mock(ActivityEventPublisher.class);
    private final ActivityProducer producer = mock(ActivityProducer.class);
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final RestTemplate restTemplate = new RestTemplate();
    private final io.github.resilience4j.circuitbreaker.CircuitBreaker circuit =
            io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("test");
    private final ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class),
            new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32])), audit, events,
            repository,
            new ActivityCache(mock(org.springframework.data.redis.core.StringRedisTemplate.class, invocation -> {
                throw new org.springframework.dao.DataAccessResourceFailureException("Redis unavailable");
            }), mapper, repository,
                    new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]))),
            new ExternalActivityClient(restTemplate, "https://fakerestapi.azurewebsites.net/api/v1/Activities",
                    circuit), mock(com.exemple.activity.service.OperationTrackingService.class));
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ActivityController(service))
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
            .setControllerAdvice(new GlobalExceptionHandler(producer, mapper))
            .addFilters(new CorrelationFilter())
            .build();

    /** Define um usuário autenticado para as requisições do teste. */
    @BeforeEach
    void authenticate() {
        // Disponibiliza o sujeito do JWT ao resolvedor de principal do controlador.
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject("user-1").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    /** Limpa a autenticação após cada teste. */
    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    /** Verifica 404 seguro e uma auditoria de leitura para atividade inexistente. */
    @Test
    void missingActivityReturns404AndOneReadAudit() throws Exception {
        // O repositório não encontra o ID; a resposta pública não deve expô-lo.
        when(repository.findByIdAndUserId("private-id", "user-1")).thenReturn(Optional.empty());
        mvc.perform(get("/activities/private-id"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andExpect(content().string(not(containsString("private-id"))));

        // A auditoria interna, diferentemente da resposta, deve identificar a atividade.
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), message.capture());
        var payload = mapper.readTree(message.getValue()).path("payload");
        assertEquals("READ", payload.path("eventType").asText());
        assertEquals("private-id", payload.path("activityId").asText());
        assertEquals(404, payload.path("statusCode").asInt());
        verifyNoInteractions(audit);
    }

    /** Conflito com atividade persistida retorna 409 sem revelar o título ou proprietário existente. */
    @Test
    void duplicateTitleReturnsConflictBeforePublishing() throws Exception {
        com.exemple.activity.model.Activity existing = new com.exemple.activity.model.Activity();
        existing.setId("existing-id");
        existing.setUserId("another-user");
        existing.setTitle("Exemplo");
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(java.util.List.of(existing));
        mvc.perform(post("/activities/create").contentType(MediaType.APPLICATION_JSON)
                        .header(CorrelationContext.HEADER, "e34662d3-52b0-4c0a-b534-52355426fa90")
                        .content("{\"title\":\"EXEMPLO\",\"completed\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Título já existente"))
                .andExpect(jsonPath("$.correlationId").value("e34662d3-52b0-4c0a-b534-52355426fa90"))
                .andExpect(content().string(not(containsString("another-user"))))
                .andExpect(content().string(not(containsString("existing-id"))));
        verifyNoInteractions(events);
    }

    /** A mesma regra de conflito também se aplica à atualização de uma atividade do usuário. */
    @Test
    void updateDuplicateTitleReturnsConflictBeforePublishing() throws Exception {
        com.exemple.activity.model.Activity own = new com.exemple.activity.model.Activity();
        own.setId("own-id");
        own.setUserId("user-1");
        com.exemple.activity.model.Activity other = new com.exemple.activity.model.Activity();
        other.setId("other-id");
        other.setTitle("Exemplo");
        when(repository.findByIdAndUserId("own-id", "user-1")).thenReturn(Optional.of(own));
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(java.util.List.of(own, other));
        mvc.perform(put("/activities/update/own-id").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"EXEMPLO\",\"completed\":false}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Título já existente"));
        verifyNoInteractions(events);
    }

    /** Uma falha da consulta MongoDB retorna 503, sem publicar o evento de criação. */
    @Test
    void unavailableMongoPreventsCreate() throws Exception {
        when(repository.findTitleCandidates(any(Pageable.class)))
                .thenThrow(new DataAccessResourceFailureException("private database address"));
        mvc.perform(post("/activities/create").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Exemplo\",\"completed\":false}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(not(containsString("private database address"))));
        verifyNoInteractions(events);
    }

    /** Verifica 503 seguro e auditoria quando a conexão com o repositório falha. */
    @Test
    void repositoryConnectionFailureReturns503() throws Exception {
        // O mock lança erro de conexão e a resposta não pode revelar o endereço privado.
        when(repository.findCacheRevisionsByUserId(eq("user-1"), any()))
                .thenThrow(new DataAccessResourceFailureException("private database address"));
        mvc.perform(get("/activities/all"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(content().string(not(containsString("private database address"))));
        verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), anyString());
    }

    /** Verifica 503 e uma auditoria com o ID gerado quando a publicação Kafka falha. */
    @Test
    void kafkaFailureIncludesGeneratedIdInSingleAudit() throws Exception {
        // Falha após gerar o ID, mas antes de confirmar a publicação do evento de criação.
        doThrow(new DependencyUnavailableException("private broker", new RuntimeException("secret")))
                .when(events).publishCreate(eq("user-1"), any(), any());
        mvc.perform(post("/activities/create").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"atividade\", \"completed\":false}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(content().string(not(containsString("private broker"))));

        // Confere que a única auditoria preserva o ID gerado e o status de falha.
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), message.capture());
        var payload = mapper.readTree(message.getValue()).path("payload");
        assertEquals("CREATE", payload.path("eventType").asText());
        assertFalse(payload.path("activityId").asText().isBlank());
        assertEquals(503, payload.path("statusCode").asInt());
        verifyNoInteractions(audit);
    }

    /** Verifica que 404 da API externa se torna 503 sem expor o corpo recebido. */
    @Test
    void upstreamNotFoundIsAServiceFailureNotMissingLocalActivity() throws Exception {
        // O 404 pertence ao servidor externo e deve ser traduzido para falha de dependência.
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo("https://fakerestapi.azurewebsites.net/api/v1/Activities"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.NOT_FOUND).body("secret upstream body"));
        mvc.perform(get("/activities"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(content().string(not(containsString("secret upstream body"))));
        server.verify();
        verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), anyString());
    }

    /** Circuito aberto responde 503 e não acessa a API externa. */
    @Test
    void openCircuitReturns503WithoutCallingExternalApi() throws Exception {
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        circuit.transitionToOpenState();
        mvc.perform(get("/activities"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));
        server.verify();
        verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), anyString());
        verifyNoInteractions(audit);
    }

    /** Verifica que uma resposta externa excessiva retorna 503 e gera auditoria. */
    @Test
    void oversizedExternalResponseReturns503WithoutExposingContents() throws Exception {
        // O servidor simulado envia um corpo acima do limite aceito pelo cliente externo.
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo("https://fakerestapi.azurewebsites.net/api/v1/Activities"))
                .andRespond(withSuccess("[{\"title\":\"" + "a".repeat(1024 * 1024) + "\"}]",
                        MediaType.APPLICATION_JSON));
        mvc.perform(get("/activities"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));
        server.verify();
        verify(producer, times(1)).publishActivity(eq(KafkaConfigEnum.LOGS), anyString());
        verifyNoInteractions(audit);
    }
}
