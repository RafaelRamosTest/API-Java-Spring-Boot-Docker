package com.exemple.activity.config;

import com.exemple.activity.controller.ActivityController;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.service.ActivityService;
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

@WebMvcTest(controllers = ActivityController.class,
        properties = {"AUTH0_DOMAIN=auth.example.com", "app.mock-error.enabled=false"})
@Import({SecurityConfig.class, SecurityErrorHandler.class, DevErrorSimulationConfig.class})
@ActiveProfiles("docker")
class DevErrorSimulationDisabledTest {
    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder decoder;
    @MockBean private ActivityService service;
    @MockBean private ActivityProducer producer;

    @Test
    void simulationIsDisabledByDefaultAndRequiresExplicitEnablement() {
        ApplicationContextRunner contextRunner = new ApplicationContextRunner()
                .withInitializer(context -> {
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                })
                .withUserConfiguration(DevErrorSimulationConfig.class);
        contextRunner.run(context -> {
            assertThat(context.getEnvironment().containsProperty("app.mock-error.enabled")).isFalse();
            assertThat(context).doesNotHaveBean(DevErrorSimulationConfig.class);
        });
        contextRunner.withPropertyValues("app.mock-error.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(DevErrorSimulationConfig.class));
        contextRunner.withPropertyValues("app.mock-error.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(DevErrorSimulationConfig.class));
    }

    @Test
    void headerDoesNotChangeNormalBehaviorWhenDisabled() throws Exception {
        when(decoder.decode("valid")).thenReturn(Jwt.withTokenValue("valid")
                .header("alg", "RS256").subject("user-1").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60)).build());
        when(service.createActivity(any(), eq("user-1"), anyString()))
                .thenReturn(new ActivityCreateRequest("id-1", "Atividade exemplo", false));
        mvc.perform(post("/activities/create").header("Authorization", "Bearer valid")
                        .header("X-Mock-Error", "500").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Atividade exemplo\",\"completed\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("id-1"));
        verify(service).createActivity(any(), eq("user-1"), anyString());
    }
}
