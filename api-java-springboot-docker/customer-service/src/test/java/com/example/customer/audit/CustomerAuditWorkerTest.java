package com.example.customer.audit;

import com.mongodb.MongoException;
import java.sql.ResultSet;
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
        when(rs.getLong(3)).thenReturn(42L);
        when(jdbc.query(contains("audit_status='PENDING'"), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });
        doThrow(new MongoException("uncertain")).doNothing()
                .when(audit).recordOperation(id.toString(), "CREATE", 42L);
        CustomerAuditWorker worker = new CustomerAuditWorker(jdbc, audit);
        worker.reconcile();
        verify(jdbc, never()).update(contains("audit_status='CONFIRMED'"), eq(id));
        worker.reconcile();
        verify(audit, times(2)).recordOperation(id.toString(), "CREATE", 42L);
        verify(jdbc).update(contains("audit_status='CONFIRMED'"), eq(id));
    }
}
