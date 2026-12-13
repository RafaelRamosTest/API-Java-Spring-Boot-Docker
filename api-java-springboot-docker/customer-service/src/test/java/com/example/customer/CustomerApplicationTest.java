package com.example.customer;

import com.mongodb.WriteConcern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "POSTGRES_JDBC_URL=jdbc:postgresql://127.0.0.1:1/test",
        "POSTGRES_USER=test", "POSTGRES_PASSWORD=test",
        "SPRING_DATA_MONGODB_URI=mongodb://127.0.0.1:1/test",
        "AUTH0_DOMAIN=issuer.example.com", "AUTH0_AUDIENCE=customer-api",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration"
})
class CustomerApplicationTest {
    @MockBean MongoTemplate mongo;
    @MockBean JwtDecoder decoder;
    @Autowired CustomerAudit audit;
    @Autowired TransactionTemplate transactions;

    @Test
    void applicationWiresPostgresTransactionsAndAcknowledgedMongoAudit() {
        assertNotNull(transactions);
        verify(mongo).setWriteConcern(WriteConcern.ACKNOWLEDGED);
        audit.record("CREATE", 42L);
        verify(mongo).insert(argThat((CustomerAudit.AuditRecord record) ->
                record.operation().equals("CREATE") && record.customerId().equals(42L)
                        && record.timestamp() != null));
    }
}
