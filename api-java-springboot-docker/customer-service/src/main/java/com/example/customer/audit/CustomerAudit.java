package com.example.customer.audit;

import com.mongodb.WriteConcern;
import java.time.Instant;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import org.springframework.stereotype.Component;

@Component
public class CustomerAudit {
    private final MongoTemplate mongo;

    CustomerAudit(MongoTemplate mongo) {
        this.mongo = mongo;
        this.mongo.setWriteConcern(WriteConcern.ACKNOWLEDGED);
    }

    public void record(String operation, Long customerId) {
        mongo.insert(new AuditRecord(operation, customerId, Instant.now()));
    }

    public void recordOperation(String id, String operation, long customerId) {
        mongo.upsert(Query.query(where("_id").is(id)),
                new Update().setOnInsert("operation", operation).setOnInsert("customerId", customerId)
                        .setOnInsert("timestamp", Instant.now()),
                "customer_audit");
    }

    @Document("customer_audit")
    public record AuditRecord(String operation, Long customerId, Instant timestamp) {
    }
}
