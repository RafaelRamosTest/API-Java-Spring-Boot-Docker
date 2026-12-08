package com.exemple.activity.config;

import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.producer.ActivityProducer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Verifica a exposição e a proteção das informações de monitoramento. */
@SpringBootTest(classes = ActuatorIntegrationTest.TestApplication.class,
        properties = {"AUTH0_DOMAIN=auth.example.com", "AUTH0_AUDIENCE=activity-api"})
@AutoConfigureMockMvc
@AutoConfigureObservability
class ActuatorIntegrationTest {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {MongoAutoConfiguration.class, MongoDataAutoConfiguration.class,
            KafkaAutoConfiguration.class, RedisAutoConfiguration.class})
    @Import({SecurityConfig.class, SecurityErrorHandler.class, TestController.class})
    static class TestApplication {}

    @RestController
    static class TestController {
        @GetMapping("/test-request")
        String request() {
            return "ok";
        }
    }

    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder decoder;
    @MockBean private ActivityProducer producer;

    /** A saúde é pública e não informa detalhes internos. */
    @Test
    void healthIsPublicAndDoesNotExposeDetails() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
    }

    /** Somente tokens com o escopo de monitoramento consultam as métricas expostas. */
    @Test
    void metricsRequireMonitoringScope() throws Exception {
        when(decoder.decode("ordinary")).thenReturn(jwt("ordinary", "read:activities"));
        when(decoder.decode("monitor")).thenReturn(jwt("monitor", "monitoring"));
        when(decoder.decode("wrong-audience")).thenReturn(Jwt.withTokenValue("wrong-audience")
                .header("alg", "RS256").subject("user").claim("scope", "monitoring")
                .audience(List.of("other-api")).issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60)).build());

        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer ordinary"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer wrong-audience"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics/jvm.memory.used").header("Authorization", "Bearer monitor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("jvm.memory.used"));
        mvc.perform(get("/actuator/env").header("Authorization", "Bearer monitor"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("propertySources"))));
    }

    /** Uma requisição processada aparece na métrica agregada de duração HTTP. */
    @Test
    void recordsHttpRequestTiming() throws Exception {
        when(decoder.decode("monitor")).thenReturn(jwt("monitor", "monitoring"));
        mvc.perform(get("/test-request").header("Authorization", "Bearer monitor"))
                .andExpect(status().isOk());
        mvc.perform(get("/actuator/metrics/http.server.requests").header("Authorization", "Bearer monitor"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("http.server.requests"))
                .andExpect(jsonPath("$.measurements[0].value").isNumber());
    }

    /** Simula um token com os escopos recebidos do provedor de identidade. */
    private Jwt jwt(String token, String scope) {
        return Jwt.withTokenValue(token).header("alg", "RS256").subject("user")
                .claim("scope", scope).audience(List.of("activity-api"))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    }
}
