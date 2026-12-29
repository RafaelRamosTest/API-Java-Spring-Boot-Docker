package com.exemple.activity.config;

import com.exemple.activity.controller.ActivityController;
import com.exemple.activity.controller.AuthController;
import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.Auth0ClientService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.ActiveProfiles;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Verifica a documentação gerada e as regras de acesso sem serviços externos. */
@SpringBootTest(classes = OpenApiIntegrationTest.TestApplication.class,
        properties = {"AUTH0_DOMAIN=auth.example.com", "AUTH0_AUDIENCE=activity-api",
                "server.address=127.0.0.1"})
@AutoConfigureMockMvc
@ActiveProfiles("local")
class OpenApiIntegrationTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {MongoAutoConfiguration.class, MongoDataAutoConfiguration.class,
            KafkaAutoConfiguration.class, RedisAutoConfiguration.class})
    @Import({SecurityConfig.class, SecurityErrorHandler.class, OpenApiConfig.class,
            ActivityController.class, AuthController.class})
    static class TestApplication {}

    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder decoder;
    @MockBean private ActivityService activityService;
    @MockBean private Auth0ClientService auth0ClientService;
    @MockBean private ActivityProducer producer;

    @Test
    void documentationIsPublicAndDescribesProtectedActivities() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("API de Atividades"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.components.schemas.ActivityCreateRequest.properties.title.minLength").value(5))
                .andExpect(jsonPath("$.components.schemas.ActivityCreateRequest.properties.title.maxLength").value(15))
                .andExpect(jsonPath("$.components.schemas.ActivityUpdateRequest.properties.title.minLength").value(5))
                .andExpect(jsonPath("$.components.schemas.ActivityUpdateRequest.properties.title.maxLength").value(15))
                .andExpect(jsonPath("$.paths['/activities/all'].get.security[0].bearerAuth").isArray())
                .andExpect(jsonPath("$.paths['/activities/all'].get.parameters", hasSize(1)))
                .andExpect(jsonPath("$.paths['/activities/all'].get.parameters[0].name").value("page"))
                .andExpect(jsonPath("$.paths['/activities/create'].post.responses['409'].description").exists())
                .andExpect(jsonPath("$.paths['/activities/update/{id}'].put.responses['409'].description").exists())
                .andExpect(jsonPath("$.paths['/auth/token'].post.security").doesNotExist());
        mvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Swagger UI")));
        mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk());
        mvc.perform(get("/activities/all")).andExpect(status().isUnauthorized());
    }
}
