package com.example.customer.controller;

import com.example.customer.config.SecurityConfig;
import com.example.customer.audit.CustomerAudit;
import com.example.customer.service.CustomerService;
import com.example.customer.service.CustomerOperations;
import com.example.customer.model.CustomerStatus;
import com.example.customer.dto.CustomerRequests;
import com.example.customer.exception.SubmissionUncertainException;
import com.example.customer.logging.CustomerRequestLoggingFilter;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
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
    @MockBean CustomerAudit audit;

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
    void logsAuthorizedAndRejectedCustomerRequests() throws Exception {
        Logger logger = (Logger) org.slf4j.LoggerFactory.getLogger(CustomerRequestLoggingFilter.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            UUID operationId = UUID.randomUUID();
            when(operations.get(operationId, "user"))
                    .thenReturn(new CustomerOperations.OperationResponse(operationId, "PENDING", null, null));
            mvc.perform(get("/customers/operations/" + operationId).header("Authorization", "Bearer valid"))
                    .andExpect(status().isOk());
            mvc.perform(get("/customers/private-value")).andExpect(status().isUnauthorized());
            assertEquals(2, appender.list.size());
            String success = appender.list.get(0).getFormattedMessage();
            String rejected = appender.list.get(1).getFormattedMessage();
            org.junit.jupiter.api.Assertions.assertTrue(
                    success.contains("method=GET route=/customers/operations/{operationId} status=200"));
            org.junit.jupiter.api.Assertions.assertFalse(success.contains(operationId.toString()));
            org.junit.jupiter.api.Assertions.assertTrue(rejected.contains("status=401"));
            org.junit.jupiter.api.Assertions.assertFalse(rejected.contains("private-value"));
            verify(audit).recordHttp(argThat(record -> "user".equals(record.userId())
                    && "READ".equals(record.eventType()) && record.statusCode() == 200
                    && record.route().equals("GET /customers/operations/{operationId}")));
            verify(audit).recordHttp(argThat(record -> record.userId() == null && record.statusCode() == 401));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void listsCustomersInPagesOfTenAndReturnsTotal() throws Exception {
        when(service.list(null, 2)).thenReturn(new CustomerService.CustomerPage(37, 2, java.util.List.of()));
        when(service.list(null, 1)).thenReturn(new CustomerService.CustomerPage(37, 1, java.util.List.of()));

        mvc.perform(get("/customers").param("pagina", "2").header("Authorization", "Bearer valid"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(37))
                .andExpect(jsonPath("$.pagina").value(2))
                .andExpect(jsonPath("$.cadastros").isArray())
                .andExpect(jsonPath("$.cadastros.length()").value(0));
        verify(service).list(null, 2);

        mvc.perform(get("/customers").header("Authorization", "Bearer valid"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(37))
                .andExpect(jsonPath("$.pagina").value(1));
        verify(service).list(null, 1);

        mvc.perform(get("/customers").param("pagina", "0").header("Authorization", "Bearer valid"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void normalizesStatusInQueriesAndUpdates() throws Exception {
        when(service.list(CustomerStatus.ATIVO, 1))
                .thenReturn(new CustomerService.CustomerPage(0, 1, java.util.List.of()));
        when(operations.submit(eq("UPDATE"), eq(42L), any(), eq("user")))
                .thenReturn(new CustomerOperations.SubmissionResponse(42L, "ok", UUID.randomUUID()));

        mvc.perform(get("/customers").param("status", " aTiVo ").header("Authorization", "Bearer valid"))
                .andExpect(status().isOk());
        verify(service).list(CustomerStatus.ATIVO, 1);
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                        .contentType(MediaType.APPLICATION_JSON).content(UPDATE.replace("INATIVO", "inativo")))
                .andExpect(status().isOk());
        verify(operations).submit(eq("UPDATE"), eq(42L),
                argThat(request -> request instanceof CustomerRequests.Update update
                        && update.status() == CustomerStatus.INATIVO), eq("user"));
        mvc.perform(get("/customers").param("status", "invalido").header("Authorization", "Bearer valid"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsWritesAndReturnsStatus() throws Exception {
        UUID id = UUID.randomUUID();
        var creation = new CustomerOperations.SubmissionResponse(41L,
                "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar", id);
        var update = new CustomerOperations.SubmissionResponse(42L,
                "Atualização em andamento. Em alguns instantes será concluído e poderá consultar", id);
        var statusResponse = new CustomerOperations.OperationResponse(id, "PENDING", null, null);
        when(operations.submit(eq("CREATE"), isNull(), any(), eq("user"))).thenReturn(creation);
        when(operations.submit(eq("UPDATE"), eq(42L), any(), eq("user"))).thenReturn(update);
        when(operations.get(id, "user")).thenReturn(statusResponse);
        mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(41))
                .andExpect(jsonPath("$.message").value(creation.message()))
                .andExpect(jsonPath("$.operationId").value(id.toString()));
        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.message").value(update.message()))
                .andExpect(jsonPath("$.operationId").value(id.toString()));
        verify(audit).recordHttp(argThat(record -> "CREATE".equals(record.eventType())
                && id.toString().equals(record.operationId()) && "user".equals(record.userId())
                && record.statusCode() == 200));
        verify(audit).recordHttp(argThat(record -> "UPDATE".equals(record.eventType())
                && id.toString().equals(record.operationId()) && "user".equals(record.userId())
                && record.statusCode() == 200));
        mvc.perform(get("/customers/operations/" + id).header("Authorization", "Bearer valid"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.codigo").doesNotExist())
                .andExpect(jsonPath("$.auditoria").doesNotExist())
                .andExpect(jsonPath("$.consulta").doesNotExist());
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
    void acceptsOnlyExactSexValuesInCreateAndUpdate() throws Exception {
        when(operations.submit(eq("CREATE"), isNull(), any(), eq("user")))
                .thenReturn(new CustomerOperations.SubmissionResponse(1L, "ok", UUID.randomUUID()));
        when(operations.submit(eq("UPDATE"), eq(42L), any(), eq("user")))
                .thenReturn(new CustomerOperations.SubmissionResponse(42L, "ok", UUID.randomUUID()));
        for (String value : new String[] {"Feminino", "Masculino"}) {
            mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON).content(VALID.replace("Feminino", value)))
                    .andExpect(status().isOk());
            mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON).content(UPDATE.replace("Feminino", value)))
                    .andExpect(status().isOk());
            verify(operations).submit(eq("CREATE"), isNull(),
                    argThat(request -> request instanceof com.example.customer.dto.CustomerRequests.Create create
                            && value.equals(create.sexo())), eq("user"));
            verify(operations).submit(eq("UPDATE"), eq(42L),
                    argThat(request -> request instanceof com.example.customer.dto.CustomerRequests.Update update
                            && value.equals(update.sexo())), eq("user"));
        }
        clearInvocations(operations);
        for (String value : new String[] {"Outro", "feminino", "MASCULINO", " Masculino", ""}) {
            mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON).content(VALID.replace("Feminino", value)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.mensagem").value("Sexo Inválido"));
            mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON).content(UPDATE.replace("Feminino", value)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.mensagem").value("Sexo Inválido"));
        }
        for (String value : new String[] {"0", "true", "null", "{}"}) {
            mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(VALID.replace("\"Feminino\"", value)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.mensagem").value("Sexo Inválido"));
            mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(UPDATE.replace("\"Feminino\"", value)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.mensagem").value("Sexo Inválido"));
        }
        verifyNoInteractions(operations);
    }

    @Test
    void reportsWhichCreateOrUpdateFieldIsInvalid() throws Exception {
        String[] invalidCreates = {
                VALID.replace("\"Nome\"", "\" \""),
                VALID.replace("29/02/2000", "31/02/2000"),
                VALID.replace("11912345678", "1191234567"),
                VALID.replace("\"Feminino\"", "\" \""),
                VALID.replace("12345678901", "123")
        };
        String[] createMessages = {
                "Nome Inválido", "Data Nascimento Inválido", "Telefone Inválido", "Sexo Inválido", "CPF Inválido"
        };
        for (int i = 0; i < invalidCreates.length; i++) {
            mvc.perform(post("/customers").header("Authorization", "Bearer valid")
                            .contentType(MediaType.APPLICATION_JSON).content(invalidCreates[i]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.mensagem").value(createMessages[i]))
                    .andExpect(jsonPath("$.codigo").doesNotExist());
        }

        mvc.perform(put("/customers/42").header("Authorization", "Bearer valid")
                        .contentType(MediaType.APPLICATION_JSON).content(UPDATE.replace("INATIVO", "INVALIDO")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.mensagem").value("Status Inválido"))
                .andExpect(jsonPath("$.codigo").doesNotExist());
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
        verify(audit).recordHttp(argThat(record -> id.toString().equals(record.operationId())
                && "ERROR".equals(record.status()) && record.statusCode() == 503));
    }
}
