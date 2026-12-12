package com.exemple.activity.config;

import com.exemple.activity.controller.ActivityController;
import com.exemple.activity.controller.AuthController;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.Auth0ClientService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Testa a desativação da simulação de erros no contexto Spring e nas requisições MockMvc. */
@WebMvcTest(controllers = {ActivityController.class, AuthController.class},
        properties = {"AUTH0_DOMAIN=auth.example.com", "AUTH0_AUDIENCE=activity-api", "app.mock-error.enabled=false"})
@Import({SecurityConfig.class, SecurityErrorHandler.class, DevErrorSimulationConfig.class})
@ActiveProfiles("docker")
class DevErrorSimulationDisabledTest {
    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder decoder;
    @MockBean private ActivityService service;
    @MockBean private ActivityProducer producer;
    @MockBean private Auth0ClientService authService;

    /** O perfil docker não disponibiliza o endpoint que usa as credenciais da aplicação. */
    @Test
    void tokenEndpointIsNotAvailableOutsideLocal() throws Exception {
        mvc.perform(post("/auth/token")).andExpect(status().isNotFound());
        verifyNoInteractions(authService);
    }

    /** Verifica que a configuração exige habilitação explícita. */
    @Test
    void simulationIsDisabledByDefaultAndRequiresExplicitEnablement() {
        // Remove propriedades externas para testar o padrão sem influência do ambiente.
        ApplicationContextRunner contextRunner = new ApplicationContextRunner()
                .withInitializer(context -> {
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                })
                .withUserConfiguration(DevErrorSimulationConfig.class);
        // Compara a ausência da propriedade com os valores explícitos false e true.
        contextRunner.run(context -> {
            assertThat(context.getEnvironment().containsProperty("app.mock-error.enabled")).isFalse();
            assertThat(context).doesNotHaveBean(DevErrorSimulationConfig.class);
        });
        contextRunner.withPropertyValues("app.mock-error.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(DevErrorSimulationConfig.class));
        contextRunner.withPropertyValues("app.mock-error.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(DevErrorSimulationConfig.class));
    }

    /** Verifica que o cabeçalho de simulação não altera a criação quando o recurso está desativado. */
    @Test
    void headerDoesNotChangeNormalBehaviorWhenDisabled() throws Exception {
        // Simula autenticação e criação bem-sucedidas apesar do cabeçalho de erro.
        when(decoder.decode("valid")).thenReturn(Jwt.withTokenValue("valid")
                .header("alg", "RS256").subject("user-1").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60)).build());
        when(service.createActivity(any(), eq("user-1"), anyString()))
                .thenReturn(new com.exemple.activity.dto.ActivityOperationResponse("id-1", "accepted", "op"));
        mvc.perform(post("/activities/create").header("Authorization", "Bearer valid")
                        .header("X-Mock-Error", "500").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Atividade\",\"completed\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("id-1"));
        verify(service).createActivity(any(), eq("user-1"), anyString());
    }
}
