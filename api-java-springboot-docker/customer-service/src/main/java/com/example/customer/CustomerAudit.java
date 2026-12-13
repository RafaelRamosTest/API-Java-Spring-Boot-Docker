package com.example.customer;

import com.mongodb.WriteConcern;
import java.time.Instant;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.stereotype.Component;

@Component
class CustomerAudit {
    private final MongoTemplate mongo;

    CustomerAudit(MongoTemplate mongo) {
        this.mongo = mongo;
        this.mongo.setWriteConcern(WriteConcern.ACKNOWLEDGED);
    }

    void record(String operation, Long customerId) {
        mongo.insert(new AuditRecord(operation, customerId, Instant.now()));
    }

    @Document("customer_audit")
    record AuditRecord(String operation, Long customerId, Instant timestamp) {
    }
}
