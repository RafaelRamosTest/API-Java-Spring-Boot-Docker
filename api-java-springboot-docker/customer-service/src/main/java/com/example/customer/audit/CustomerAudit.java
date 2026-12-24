package com.example.customer.audit;

import com.mongodb.WriteConcern;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import org.springframework.stereotype.Component;

/** Persiste auditorias no MongoDB para registrar consultas, requisições e resultados de operações. */
@Component
public class CustomerAudit {
    private final MongoTemplate mongo;

    /** Configura gravações confirmadas para que falhas de auditoria possam ser detectadas. */
    CustomerAudit(MongoTemplate mongo) {
        this.mongo = mongo;
        this.mongo.setWriteConcern(WriteConcern.ACKNOWLEDGED);
    }

    /** Registra uma operação de serviço para manter um histórico das consultas e escritas síncronas. */
    public void record(String operation, Long customerId) {
        mongo.insert(new AuditRecord(operation, customerId, Instant.now()));
    }

    /** Registra o resultado de uma requisição HTTP sem armazenar seu corpo ou parâmetros. */
    public void recordHttp(HttpAuditRecord record) {
        mongo.insert(record);
    }

    /** Registra o resultado assíncrono usando o ID como chave, para tornar reenvios idempotentes. */
    public void recordOperation(String id, String operation, Long customerId, String subject,
                                String outcome, Instant completedAt, String errorCode) {
        boolean failed = "FAILED".equals(outcome);
        String route = "CREATE".equals(operation) ? "POST /customers" : "PUT /customers/{id}";
        mongo.upsert(Query.query(where("_id").is(id)),
                new Update().setOnInsert("operation", operation).setOnInsert("customerId", customerId)
                        .setOnInsert("recordType", "OPERATION_RESULT").setOnInsert("operationId", id)
                        .setOnInsert("eventType", operation).setOnInsert("userId", subject)
                        .setOnInsert("timestamp", completedAt).setOnInsert("route", route)
                        .setOnInsert("status", failed ? "ERROR" : "SUCCESS")
                        .setOnInsert("errorMessage", failed ? "Falha na operação" : null)
                        .setOnInsert("errorCode", errorCode),
                "customer_audit");
    }

    /** Dados de auditoria HTTP, separados dos resultados das operações assíncronas. */
    @Document("customer_http_audit")
    public record HttpAuditRecord(@Id String id, String recordType, String eventType, String userId,
                                  Instant timestamp, String route, Integer statusCode, String status,
                                  String errorMessage, String operationId) {}

    /** Registro simples de uma operação de serviço e do instante em que foi auditada. */
    @Document("customer_audit")
    public record AuditRecord(String operation, Long customerId, Instant timestamp) {
    }
}
