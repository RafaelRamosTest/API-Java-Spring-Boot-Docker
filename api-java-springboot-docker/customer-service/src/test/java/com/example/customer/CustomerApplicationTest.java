package com.example.customer;

import com.example.customer.audit.CustomerAudit;
import com.mongodb.WriteConcern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "POSTGRES_JDBC_URL=jdbc:postgresql://127.0.0.1:1/test",
        "POSTGRES_USER=test", "POSTGRES_PASSWORD=test",
        "SPRING_DATA_MONGODB_URI=mongodb://127.0.0.1:1/test",
        "AUTH0_DOMAIN=issuer.example.com", "AUTH0_AUDIENCE=customer-api",
        "CUSTOMER_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "SPRING_KAFKA_BOOTSTRAP_SERVERS=broker.example:9092",
        "SPRING_DATA_REDIS_HOST=redis.example",
        "spring.kafka.listener.auto-startup=false",
        "CUSTOMER_DISPATCH_INTERVAL_MS=3600000", "CUSTOMER_AUDIT_INTERVAL_MS=3600000",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration"
})
class CustomerApplicationTest {
    @MockBean MongoTemplate mongo;
    @MockBean JwtDecoder decoder;
    @Autowired CustomerAudit audit;
    @Autowired TransactionTemplate transactions;
    @Autowired KafkaProperties kafkaProperties;
    @Autowired RedisProperties redisProperties;

    @Test
    void applicationWiresPostgresTransactionsAndAcknowledgedMongoAudit() {
        assertNotNull(transactions);
        verify(mongo).setWriteConcern(WriteConcern.ACKNOWLEDGED);
        audit.record("CREATE", 42L);
        verify(mongo).insert(argThat((CustomerAudit.AuditRecord record) ->
                record.operation().equals("CREATE") && record.customerId().equals(42L)
                        && record.timestamp() != null));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("broker.example:9092"),
                kafkaProperties.getBootstrapServers());
        org.junit.jupiter.api.Assertions.assertEquals("redis.example", redisProperties.getHost());
    }
}
