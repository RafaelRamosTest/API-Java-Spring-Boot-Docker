package com.example.customer;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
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
    @MockBean JwtDecoder decoder;

    private static final String VALID = """
            {"nome":"Nome","cpf":"12345678901","dataNascimento":"29/02/2000",
             "telefone":"11912345678","sexo":"Feminino"}
            """;

    private void authenticated() {
        when(decoder.decode("valid")).thenReturn(Jwt.withTokenValue("valid").header("alg", "RS256")
                .subject("user").claim("scope", "read").build());
    }

    @Test
    void routesRequireAuthentication() throws Exception {
        mvc.perform(get("/customers")).andExpect(status().isUnauthorized());
        mvc.perform(post("/customers").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void createsAndFormatsDatabaseValues() throws Exception {
        authenticated();
        Customer result = new Customer(42, "Nome", "12345678901", LocalDate.of(2000, 2, 29),
                "11912345678", "Feminino", CustomerStatus.ATIVO, OffsetDateTime.parse("2024-01-01T10:00:00Z"));
        when(service.create(any())).thenReturn(result);
        mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                        .contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.dataNascimento").value("29/02/2000"))
                .andExpect(jsonPath("$.status").value("ATIVO"))
                .andExpect(jsonPath("$.dataCriacao").exists());
    }

    @Test
    void rejectsMalformedFieldsDatesStatusAndImmutableCpf() throws Exception {
        authenticated();
        String[] invalidCreates = {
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
        for (String body : invalidCreates) {
            mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        String update = """
                {"nome":"Nome","dataNascimento":"29/02/2000","telefone":"11912345678",
                 "sexo":"Feminino","status":"INVALIDO"}
                """;
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(update)).andExpect(status().isBadRequest());
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON)
                .content(update.replace("INVALIDO", "ATIVO").replace("\"nome\":", "\"cpf\":\"12345678901\",\"nome\":")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/customers").param("status", "").header("Authorization", "Bearer valid"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/customers/0").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(update.replace("INVALIDO", "ATIVO")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void supportsListLookupAndUpdateAndSurfacesAuditFailure() throws Exception {
        authenticated();
        when(service.list(CustomerStatus.INATIVO)).thenReturn(List.of());
        mvc.perform(get("/customers").param("status", "INATIVO").header("Authorization", "Bearer valid"))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        when(service.findByCpf("12345678901")).thenThrow(new CustomerException("CADASTRO_INATIVO", 409));
        mvc.perform(post("/customers/consultas").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content("{\"cpf\":\"12345678901\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.codigo").value("CADASTRO_INATIVO"));
        when(service.update(eq(42L), any())).thenThrow(new AuditUnavailableException(42L, true));
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"nome":"Nome","dataNascimento":"29/02/2000","telefone":"11912345678",
                         "sexo":"Feminino","status":"INATIVO"}
                        """)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.gravacaoConfirmada").value(true))
                .andExpect(jsonPath("$.customerId").value(42));
    }
}
