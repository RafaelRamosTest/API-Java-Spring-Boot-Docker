package com.exemple.activity.config;

import com.exemple.activity.exception.SecurityErrorHandler;
import com.exemple.activity.logging.CorrelationContext;
import com.exemple.activity.logging.CorrelationFilter;
import com.exemple.activity.producer.ActivityProducer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = SecurityErrorIntegrationTest.RestrictedController.class,
        properties = "AUTH0_DOMAIN=auth.example.com")
@Import({SecurityConfig.class, SecurityErrorHandler.class, CorrelationFilter.class,
        SecurityErrorIntegrationTest.RestrictedController.class})
class SecurityErrorIntegrationTest {

    private static final String ID = "e34662d3-52b0-4c0a-b534-52355426fa90";
    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder jwtDecoder;
    @MockBean private ActivityProducer producer;

    @RestController
    static class RestrictedController {
        @GetMapping("/restricted")
        @PreAuthorize("hasAuthority('admin')")
        public String restricted() {
            return "ok";
        }
    }

    @Test
    void missingAndInvalidBearerTokensReturnSafeJsonAndChallenge() throws Exception {
        mvc.perform(get("/restricted").header(CorrelationContext.HEADER, ID))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("Bearer")))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").value(ID));

        when(jwtDecoder.decode("secret-token")).thenThrow(new BadJwtException("private diagnostic"));
        mvc.perform(get("/restricted").header(CorrelationContext.HEADER, ID)
                        .header("Authorization", "Bearer secret-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("invalid_token")))
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.not(containsString("private diagnostic"))))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").value(ID))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("secret-token"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("private diagnostic"))));
        verifyNoInteractions(producer);
    }

    @Test
    void malformedBearerTokenIsRejected() throws Exception {
        mvc.perform(get("/restricted").header(CorrelationContext.HEADER, ID)
                        .header("Authorization", "Bearer invalid token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.correlationId").value(ID));
    }

    @Test
    void jwtServiceFailureReturnsServiceUnavailable() throws Exception {
        when(jwtDecoder.decode("token")).thenThrow(new JwtException("private diagnostic"));
        mvc.perform(get("/restricted").header(CorrelationContext.HEADER, ID)
                        .header("Authorization", "Bearer token"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.correlationId").value(ID))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("private diagnostic"))));
        verifyNoInteractions(producer);
    }

    @Test
    void deniedAuthenticatedUserGetsForbiddenJson() throws Exception {
        Jwt jwt = Jwt.withTokenValue("valid").header("alg", "RS256").subject("user")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        when(jwtDecoder.decode("valid")).thenReturn(jwt);

        mvc.perform(get("/restricted").header(CorrelationContext.HEADER, ID)
                        .header("Authorization", "Bearer valid"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("WWW-Authenticate", containsString("Bearer")))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.correlationId").value(ID));
        verifyNoInteractions(producer);
    }
}
