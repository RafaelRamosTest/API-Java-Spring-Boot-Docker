package com.example.customer;

import com.example.customer.service.CustomerOperations;
import com.example.customer.audit.CustomerAudit;
import com.example.customer.service.CustomerService;
import com.example.customer.dto.CustomerRequests;
import com.example.customer.exception.CustomerException;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named = "customer.integration", matches = "true")
@SpringBootTest(properties = {
        "AUTH0_DOMAIN=example.invalid",
        "AUTH0_AUDIENCE=integration-test",
        "CUSTOMER_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "spring.kafka.listener.auto-startup=false",
        "CUSTOMER_DISPATCH_INTERVAL_MS=3600000", "CUSTOMER_AUDIT_INTERVAL_MS=3600000",
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://example.invalid/jwks"
})
class CustomerRealDatabasesTest {
    @Autowired CustomerService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired MongoTemplate mongo;
    @Autowired CustomerOperations operations;
    @Autowired CustomerAudit audit;
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired StringRedisTemplate redis;
    @MockBean KafkaTemplate<String, String> kafka;

    @BeforeEach
    void isolateExternalServices() {
        lenient().when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> required("CUSTOMER_TEST_JDBC_URL"));
        registry.add("spring.datasource.username", () -> required("CUSTOMER_TEST_PG_USER"));
        registry.add("spring.datasource.password", () -> required("CUSTOMER_TEST_PG_PASSWORD"));
        registry.add("spring.data.mongodb.uri", () -> required("CUSTOMER_TEST_MONGO_URI"));
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", () -> required("CUSTOMER_TEST_REDIS_PORT"));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.ssl.enabled", () -> "false");
        registry.add("spring.data.redis.database", () -> "0");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing integration test environment variable: " + name);
        }
        return value;
    }

    @Test
    void persistsAndAuditsCustomerLifecycle() throws Exception {
        var create = new CustomerRequests.Create("Cliente Teste", "12345678901",
                LocalDate.of(1990, 3, 5), "11912345678", "Feminino");
        Customer created = service.create(create);
        assertTrue(created.id() > 0);
        assertNotNull(created.dataCriacao());
        assertEquals(CustomerStatus.ATIVO, created.status());
        assertEquals(created, service.findByCpf(create.cpf()));
        assertEquals(created, service.findByCpf(create.cpf()));
        Set<String> cpfKeys = redis.keys("customer:cpf:v1:*");
        assertNotNull(cpfKeys);
        assertEquals(1, cpfKeys.size());
        String cpfKey = cpfKeys.iterator().next();
        assertFalse(cpfKey.contains(create.cpf()));
        assertFalse(redis.opsForValue().get(cpfKey).contains(create.cpf()));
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
        assertTrue(service.list(CustomerStatus.ATIVO, 1).cadastros().isEmpty());
        var page = service.list(CustomerStatus.INATIVO, 1);
        assertEquals(1, page.total());
        assertEquals(1, page.pagina());
        assertEquals(List.of(updated), page.cadastros());
        assertEquals(page, service.list(CustomerStatus.INATIVO, 1));
        Set<String> pageKeys = redis.keys("customer:page:v1:*");
        assertNotNull(pageKeys);
        assertEquals(2, pageKeys.size());
        CustomerException inactive = assertThrows(CustomerException.class, () -> service.findByCpf(create.cpf()));
        assertEquals("CADASTRO_INATIVO", inactive.code());
        assertEquals(409, inactive.status());
        CustomerException duplicateInactive = assertThrows(CustomerException.class, () -> service.create(create));
        assertEquals("CPF_DUPLICADO", duplicateInactive.code());
        assertEquals("INATIVO", jdbc.queryForObject("SELECT status FROM customers WHERE id = ?",
                String.class, created.id()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM customers", Integer.class));

        List<Document> events = mongo.getCollection("customer_audit").find().into(new java.util.ArrayList<>());
        assertEquals(8, events.size());
        var counts = events.stream().collect(java.util.stream.Collectors.groupingBy(
                event -> event.getString("operation"), java.util.stream.Collectors.counting()));
        assertEquals(java.util.Map.of("CREATE", 1L, "CONSULT", 3L, "UPDATE", 1L, "LIST", 3L), counts);
        for (Document event : events) {
            assertTrue(Set.of("_id", "_class", "operation", "customerId", "timestamp").containsAll(event.keySet()));
            assertNotNull(event.getDate("timestamp"));
            if (!"LIST".equals(event.getString("operation"))) {
                assertEquals(created.id(), ((Number) event.get("customerId")).longValue());
            } else {
                assertNull(event.get("customerId"));
            }
        }

        assertConcurrentOperations();
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                context.getBean("customerAuditWorker"), "reconcile");
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                context.getBean("customerAuditWorker"), "reconcile");
        List<Document> results = mongo.getCollection("customer_audit")
                .find(new Document("recordType", "OPERATION_RESULT")).into(new java.util.ArrayList<>());
        assertEquals(3, results.size());
        assertEquals(1, results.stream().filter(event -> "SUCCESS".equals(event.getString("status"))).count());
        assertEquals(2, results.stream().filter(event -> "ERROR".equals(event.getString("status"))).count());
        for (Document event : results) {
            assertNotNull(event.getString("operationId"));
            assertNotNull(event.getString("userId"));
            assertNotNull(event.getDate("timestamp"));
            assertFalse(event.containsKey("statusCode"));
            assertTrue(event.getString("route").equals("POST /customers")
                    || event.getString("route").equals("PUT /customers/{id}"));
            if ("ERROR".equals(event.getString("status"))) {
                assertEquals("Falha na operação", event.getString("errorMessage"));
                assertTrue(Set.of("CPF_DUPLICADO", "CLIENTE_NAO_ENCONTRADO").contains(event.getString("errorCode")));
            }
        }
        assertEquals(3, jdbc.queryForObject(
                "SELECT count(*) FROM customer_operations WHERE audit_status='CONFIRMED'", Integer.class));
        var http = new CustomerAudit.HttpAuditRecord(java.util.UUID.randomUUID().toString(), "HTTP_RESPONSE",
                "CREATE", "owner", java.time.Instant.now(), "POST /customers", 400, "ERROR",
                "Falha na operação", null);
        audit.recordHttp(http);
        Document storedHttp = mongo.getCollection("customer_http_audit")
                .find(new Document("_id", http.id())).first();
        assertNotNull(storedHttp);
        assertEquals("owner", storedHttp.getString("userId"));
        assertEquals(400, storedHttp.getInteger("statusCode"));
        assertEquals("Falha na operação", storedHttp.getString("errorMessage"));
    }

    private void assertConcurrentOperations() throws Exception {
        var asynchronous = new CustomerRequests.Create("Outra Pessoa", "22345678901",
                LocalDate.of(1990, 3, 5), "11912345678", "Feminino");
        var first = operations.submit("CREATE", null, asynchronous, "owner");
        var second = operations.submit("CREATE", null, asynchronous, "another-owner");
        assertTrue(first.id() > 0);
        assertTrue(second.id() > 0);
        assertNotEquals(first.id(), second.id());
        String stored = jdbc.queryForObject("SELECT payload FROM customer_operations WHERE id=?", String.class,
                first.operationId());
        assertNotNull(stored);
        assertFalse(stored.contains(asynchronous.cpf()));
        assertEquals("PENDING", operations.get(first.operationId(), "owner").status());
        assertThrows(CustomerException.class, () -> operations.get(first.operationId(), "another-owner"));

        var executor = java.util.concurrent.Executors.newFixedThreadPool(3);
        try {
            var a = executor.submit(() -> operations.process(first.operationId()));
            var b = executor.submit(() -> operations.process(first.operationId()));
            var c = executor.submit(() -> operations.process(second.operationId()));
            a.get();
            b.get();
            c.get();
        } finally {
            executor.shutdownNow();
        }
        var firstResult = operations.get(first.operationId(), "owner");
        var secondResult = operations.get(second.operationId(), "another-owner");
        assertEquals(Set.of("SUCCEEDED", "FAILED"),
                new java.util.HashSet<>(List.of(firstResult.status(), secondResult.status())));
        if ("SUCCEEDED".equals(firstResult.status())) {
            assertEquals(first.id(), firstResult.customerId());
        } else {
            assertEquals(second.id(), secondResult.customerId());
        }
        assertEquals("CPF_DUPLICADO", firstResult.codigo() == null ? secondResult.codigo() : firstResult.codigo());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM customers WHERE cpf=?", Integer.class,
                asynchronous.cpf()));
        var missing = operations.submit("UPDATE", Long.MAX_VALUE,
                new CustomerRequests.Update("Nome", LocalDate.of(2000, 1, 1), "11912345678",
                        "Outro", CustomerStatus.ATIVO), "owner");
        operations.process(missing.operationId());
        assertEquals("CLIENTE_NAO_ENCONTRADO", operations.get(missing.operationId(), "owner").codigo());
    }
}
