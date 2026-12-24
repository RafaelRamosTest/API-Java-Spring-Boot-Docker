package com.example.customer.audit;

import com.mongodb.MongoException;
import java.util.UUID;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Reconcilia resultados assíncronos pendentes de auditoria entre PostgreSQL e MongoDB. */
@Component
class CustomerAuditWorker {
    private static final Logger log = LoggerFactory.getLogger(CustomerAuditWorker.class);
    private final JdbcTemplate jdbc;
    private final CustomerAudit audit;

    /** Recebe as dependências para consultar pendências e registrar sua auditoria. */
    CustomerAuditWorker(JdbcTemplate jdbc, CustomerAudit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /** Reenvia resultados finalizados e só confirma a pendência após o registro no MongoDB. */
    @Scheduled(fixedDelayString = "${CUSTOMER_AUDIT_INTERVAL_MS:5000}")
    void reconcile() {
        try {
            var pending = jdbc.query("SELECT id, operation_type, result_id, subject, status, completed_at, result_code "
                            + "FROM customer_operations WHERE status IN ('SUCCEEDED', 'FAILED') "
                            + "AND audit_status='PENDING' ORDER BY completed_at LIMIT 100",
                    (rs, n) -> new AuditPending(rs.getObject(1, UUID.class), rs.getString(2),
                            rs.getObject(3, Long.class), rs.getString(4), rs.getString(5),
                            rs.getObject(6, OffsetDateTime.class), rs.getString(7)));
            for (AuditPending item : pending) {
                try {
                    audit.recordOperation(item.id().toString(), item.type(), item.customerId(), item.subject(),
                            item.status(), item.completedAt().toInstant(), item.resultCode());
                    jdbc.update("UPDATE customer_operations SET audit_status='CONFIRMED' WHERE id=?",
                            item.id());
                } catch (DataAccessException | MongoException ex) {
                    log.warn("Customer audit not confirmed; it will be retried");
                }
            }
        } catch (DataAccessException ex) {
            log.warn("Customer audit reconciliation unavailable; it will be retried");
        }
    }

    /** Agrupa os campos necessários para auditar uma operação pendente. */
    private record AuditPending(UUID id, String type, Long customerId, String subject, String status,
                                OffsetDateTime completedAt, String resultCode) {}
}
