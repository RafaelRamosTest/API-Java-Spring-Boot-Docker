package com.exemple.activity.config;

import com.exemple.activity.exception.SecurityErrorHandler;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Valida tokens assinados usando o decoder e os validadores reais do Spring Boot. */
@SpringBootTest(classes = JwtAudienceIntegrationTest.TestApplication.class)
@AutoConfigureMockMvc
class JwtAudienceIntegrationTest {
    private static final String ISSUER = "https://issuer.example.com/";
    private static RSAKey key;
    private static HttpServer jwks;

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({SecurityConfig.class, SecurityErrorHandler.class, TestController.class})
    static class TestApplication {}

    @RestController
    static class TestController {
        @GetMapping("/activities/check")
        String check() { return "ok"; }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        key = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate()).keyID("test").build();
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/jwks", exchange -> {
            byte[] data = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, data.length);
            try (var body = exchange.getResponseBody()) { body.write(data); }
        });
        jwks.start();
        registry.add("AUTH0_AUDIENCE", () -> "activity-api");
        registry.add("AUTH0_DOMAIN", () -> "issuer.example.com");
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + jwks.getAddress().getPort() + "/jwks");
    }

    @AfterAll
    static void stopServer() { if (jwks != null) jwks.stop(0); }

    @Autowired private MockMvc mvc;

    @Test
    void acceptsCorrectAudienceAndRejectsMissingWrongOrInvalidClaims() throws Exception {
        mvc.perform(get("/activities/check").header("Authorization", "Bearer " + token("activity-api", ISSUER, 300)))
                .andExpect(status().isOk());
        mvc.perform(get("/activities/check").header("Authorization", "Bearer " + token("other-api", ISSUER, 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/activities/check").header("Authorization", "Bearer " + token(null, ISSUER, 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/metrics").header("Authorization", "Bearer " + token("other-api", ISSUER, 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/activities/check").header("Authorization", "Bearer " + token("activity-api", "https://wrong/", 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/activities/check").header("Authorization", "Bearer " + token("activity-api", ISSUER, -300)))
                .andExpect(status().isUnauthorized());
    }

    private String token(String audience, String issuer, int expiresInSeconds) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject("user").issuer(issuer)
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(Instant.now().plusSeconds(expiresInSeconds)));
        if (audience != null) claims.audience(List.of(audience));
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
