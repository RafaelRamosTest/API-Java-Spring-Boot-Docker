package com.example.customer;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "customer.integration", matches = "true")
@SpringBootTest(properties = {
        "AUTH0_DOMAIN=example.invalid",
        "AUTH0_AUDIENCE=integration-test",
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://example.invalid/jwks"
})
class CustomerRealDatabasesTest {
    @Autowired CustomerService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired MongoTemplate mongo;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> required("CUSTOMER_TEST_JDBC_URL"));
        registry.add("spring.datasource.username", () -> required("CUSTOMER_TEST_PG_USER"));
        registry.add("spring.datasource.password", () -> required("CUSTOMER_TEST_PG_PASSWORD"));
        registry.add("spring.data.mongodb.uri", () -> required("CUSTOMER_TEST_MONGO_URI"));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing integration test environment variable: " + name);
        }
        return value;
    }

    @Test
    void persistsAndAuditsCustomerLifecycle() {
        var create = new CustomerRequests.Create("Cliente Teste", "12345678901",
                LocalDate.of(1990, 3, 5), "11912345678", "Feminino");
        Customer created = service.create(create);
        assertTrue(created.id() > 0);
        assertNotNull(created.dataCriacao());
        assertEquals(CustomerStatus.ATIVO, created.status());
        assertEquals(created, service.findByCpf(create.cpf()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM customers WHERE id = ?", Integer.class, created.id()));

        CustomerException duplicate = assertThrows(CustomerException.class, () -> service.create(create));
        assertEquals("CPF_DUPLICADO", duplicate.code());
        assertEquals(409, duplicate.status());
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(
                "INSERT INTO customers (nome, cpf, data_nascimento, telefone, sexo, status) VALUES (?, ?, ?, ?, ?, ?)",
                create.nome(), create.cpf(), create.dataNascimento(), create.telefone(), create.sexo(), "ATIVO"));

        var update = new CustomerRequests.Update("Cliente Alterado", LocalDate.of(1991, 4, 6),
                "11987654321", "Outro", CustomerStatus.INATIVO);
        Customer updated = service.update(created.id(), update);
        assertEquals(created.id(), updated.id());
        assertEquals(created.cpf(), updated.cpf());
        assertEquals(created.dataCriacao(), updated.dataCriacao());
        assertEquals(update.nome(), updated.nome());
        assertEquals(update.dataNascimento(), updated.dataNascimento());
        assertEquals(update.telefone(), updated.telefone());
        assertEquals(update.sexo(), updated.sexo());
        assertEquals(CustomerStatus.INATIVO, updated.status());
        assertEquals(List.of(updated), service.list(CustomerStatus.INATIVO));
        assertTrue(service.list(CustomerStatus.ATIVO).isEmpty());
        CustomerException inactive = assertThrows(CustomerException.class, () -> service.findByCpf(create.cpf()));
        assertEquals("CADASTRO_INATIVO", inactive.code());
        assertEquals(409, inactive.status());
        CustomerException duplicateInactive = assertThrows(CustomerException.class, () -> service.create(create));
        assertEquals("CPF_DUPLICADO", duplicateInactive.code());
        assertEquals("INATIVO", jdbc.queryForObject("SELECT status FROM customers WHERE id = ?",
                String.class, created.id()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM customers", Integer.class));

        List<Document> events = mongo.getCollection("customer_audit").find().into(new java.util.ArrayList<>());
        assertEquals(6, events.size());
        assertEquals(List.of("CREATE", "CONSULT", "UPDATE", "LIST", "LIST", "CONSULT"),
                events.stream().map(event -> event.getString("operation")).toList());
        for (Document event : events) {
            assertTrue(Set.of("_id", "_class", "operation", "customerId", "timestamp").containsAll(event.keySet()));
            assertNotNull(event.getDate("timestamp"));
            if (!"LIST".equals(event.getString("operation"))) {
                assertEquals(created.id(), ((Number) event.get("customerId")).longValue());
            } else {
                assertNull(event.get("customerId"));
            }
        }
    }
}
