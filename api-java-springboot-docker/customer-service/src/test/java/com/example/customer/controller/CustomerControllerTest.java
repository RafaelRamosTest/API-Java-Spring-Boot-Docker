package com.example.customer.controller;

import com.example.customer.config.SecurityConfig;
import com.example.customer.service.CustomerService;
import com.example.customer.service.CustomerOperations;
import com.example.customer.exception.SubmissionUncertainException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(value = CustomerController.class, properties = {
        "AUTH0_DOMAIN=issuer.example.com", "AUTH0_AUDIENCE=customer-api",
        "spring.jackson.deserialization.fail-on-unknown-properties=true"
})
@Import(SecurityConfig.class)
class CustomerControllerTest {
    @Autowired MockMvc mvc;
    @MockBean CustomerService service;
    @MockBean CustomerOperations operations;
    @MockBean JwtDecoder decoder;

    private static final String VALID = """
            {"nome":"Nome","cpf":"12345678901","dataNascimento":"29/02/2000",
             "telefone":"11912345678","sexo":"Feminino"}
            """;
    private static final String UPDATE = """
            {"nome":"Nome","dataNascimento":"29/02/2000","telefone":"11912345678",
             "sexo":"Feminino","status":"INATIVO"}
            """;

    @BeforeEach
    void authenticate() {
        when(decoder.decode("valid")).thenReturn(Jwt.withTokenValue("valid").header("alg", "RS256")
                .subject("user").claim("scope", "read").build());
    }

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/customers")).andExpect(status().isUnauthorized());
        mvc.perform(get("/customers/operations/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
        mvc.perform(post("/customers").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service, operations);
    }

    @Test
    void acceptsWritesAndReturnsStatus() throws Exception {
        UUID id = UUID.randomUUID();
        var response = new CustomerOperations.OperationResponse(id, "PENDING", null, null, "PENDING",
                "/customers/operations/" + id);
        when(operations.submit(eq("CREATE"), isNull(), any(), eq("user"))).thenReturn(response);
        when(operations.submit(eq("UPDATE"), eq(42L), any(), eq("user"))).thenReturn(response);
        when(operations.get(id, "user")).thenReturn(response);
        mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.operationId").value(id.toString()));
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get("/customers/operations/" + id).header("Authorization", "Bearer valid"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void rejectsInvalidFieldsAndImmutableCpf() throws Exception {
        String[] invalid = {
                VALID.replace("29/02/2000", "31/02/2000"),
                VALID.replace("29/02/2000", "01/01/0000"),
                VALID.replace("29/02/2000", "2000-02-29"),
                VALID.replace("12345678901", "123.456.789-01"),
                VALID.replace("11912345678", "1191234567"),
                VALID.replace("\"Nome\"", "\" \""),
                VALID.replace("\"Nome\"", "\"" + "a".repeat(51) + "\""),
                VALID.replace("\"Feminino\"", "\"" + "a".repeat(10) + "\""),
                VALID.replace("\"sexo\":\"Feminino\"", "\"sexo\":\"Feminino\",\"status\":\"ATIVO\"")
        };
        for (String body : invalid) {
            mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE.replace("INATIVO", "INVALIDO")))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE.replace("\"nome\":", "\"cpf\":\"12345678901\",\"nome\":")))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/customers/0").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE)).andExpect(status().isBadRequest());
        mvc.perform(get("/customers").param("status", "").header("Authorization", "Bearer valid"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(operations);
    }

    @Test
    void reportsUncertainAcceptanceWithOperationId() throws Exception {
        UUID id = UUID.randomUUID();
        when(operations.submit(eq("CREATE"), isNull(), any(), eq("user")))
                .thenThrow(new SubmissionUncertainException(id, new IllegalStateException()));
        mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.codigo").value("CONFIRMACAO_INCERTA"))
                .andExpect(jsonPath("$.operationId").value(id.toString()));
    }
}
