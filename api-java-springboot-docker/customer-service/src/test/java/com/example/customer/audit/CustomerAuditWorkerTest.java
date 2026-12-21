package com.example.customer.audit;

import com.mongodb.MongoException;
import java.sql.ResultSet;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerAuditWorkerTest {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test
    void retriesUnconfirmedAuditAndMarksOnlyConfirmedAudits() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CustomerAudit audit = mock(CustomerAudit.class);
        UUID id = UUID.randomUUID();
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject(1, UUID.class)).thenReturn(id);
        when(rs.getString(2)).thenReturn("CREATE");
        when(rs.getObject(3, Long.class)).thenReturn(42L);
        when(rs.getString(4)).thenReturn("owner");
        when(rs.getString(5)).thenReturn("SUCCEEDED");
        OffsetDateTime completedAt = OffsetDateTime.parse("2026-01-01T12:00:00Z");
        when(rs.getObject(6, OffsetDateTime.class)).thenReturn(completedAt);
        when(jdbc.query(contains("audit_status='PENDING'"), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });
        doThrow(new MongoException("uncertain")).doNothing()
                .when(audit).recordOperation(id.toString(), "CREATE", 42L, "owner",
                        "SUCCEEDED", completedAt.toInstant(), null);
        CustomerAuditWorker worker = new CustomerAuditWorker(jdbc, audit);
        worker.reconcile();
        verify(jdbc, never()).update(contains("audit_status='CONFIRMED'"), eq(id));
        worker.reconcile();
        verify(audit, times(2)).recordOperation(id.toString(), "CREATE", 42L, "owner",
                "SUCCEEDED", completedAt.toInstant(), null);
        verify(jdbc).update(contains("audit_status='CONFIRMED'"), eq(id));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test
    void reconcilesFailedOperationWithOriginalSubject() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CustomerAudit audit = mock(CustomerAudit.class);
        UUID id = UUID.randomUUID();
        OffsetDateTime completedAt = OffsetDateTime.parse("2026-01-01T12:00:00Z");
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject(1, UUID.class)).thenReturn(id);
        when(rs.getString(2)).thenReturn("UPDATE");
        when(rs.getObject(3, Long.class)).thenReturn(null);
        when(rs.getString(4)).thenReturn("owner");
        when(rs.getString(5)).thenReturn("FAILED");
        when(rs.getObject(6, OffsetDateTime.class)).thenReturn(completedAt);
        when(rs.getString(7)).thenReturn("CLIENTE_NAO_ENCONTRADO");
        when(jdbc.query(contains("'FAILED'"), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });

        new CustomerAuditWorker(jdbc, audit).reconcile();

        verify(audit).recordOperation(id.toString(), "UPDATE", null, "owner", "FAILED",
                completedAt.toInstant(), "CLIENTE_NAO_ENCONTRADO");
        verify(jdbc).update(contains("audit_status='CONFIRMED'"), eq(id));
    }
}
