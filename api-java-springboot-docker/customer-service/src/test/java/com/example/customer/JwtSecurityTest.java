package com.example.customer;

import com.example.customer.config.SecurityConfig;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = JwtSecurityTest.TestApplication.class)
@AutoConfigureMockMvc
class JwtSecurityTest {
    private static RSAKey key;
    private static HttpServer jwks;

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration.class,
            org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration.class,
            org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration.class
    })
    @Import({SecurityConfig.class, TestController.class})
    static class TestApplication {
    }

    @RestController
    static class TestController {
        @GetMapping("/customers/check")
        String check() {
            return "ok";
        }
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
            try (var body = exchange.getResponseBody()) {
                body.write(data);
            }
        });
        jwks.start();
        registry.add("AUTH0_DOMAIN", () -> "issuer.example.com");
        registry.add("AUTH0_AUDIENCE", () -> "customer-api");
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + jwks.getAddress().getPort() + "/jwks");
    }

    @AfterAll
    static void stopServer() {
        if (jwks != null) {
            jwks.stop(0);
        }
    }

    @Autowired MockMvc mvc;

    @Test
    void checksSignatureIssuerAudienceAndExpiration() throws Exception {
        mvc.perform(get("/customers/check").header("Authorization",
                "Bearer " + token("customer-api", "https://issuer.example.com/", 300)))
                .andExpect(status().isOk());
        mvc.perform(get("/customers/check").header("Authorization",
                "Bearer " + token("other", "https://issuer.example.com/", 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/customers/check").header("Authorization",
                "Bearer " + token(null, "https://issuer.example.com/", 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/customers/check").header("Authorization",
                "Bearer " + token("customer-api", "https://wrong.example.com/", 300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/customers/check").header("Authorization",
                "Bearer " + token("customer-api", "https://issuer.example.com/", -300)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/customers/check").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
    }

    private String token(String audience, String issuer, int expiresInSeconds) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject("user").issuer(issuer)
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(Instant.now().plusSeconds(expiresInSeconds)));
        if (audience != null) {
            claims.audience(List.of(audience));
        }
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
