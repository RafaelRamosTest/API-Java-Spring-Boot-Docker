package com.example.customer.service;

import com.example.customer.crypto.CustomerCipher;
import com.example.customer.dto.CustomerWriteEvent;
import com.example.customer.dto.CustomerRequests;
import com.example.customer.exception.CustomerException;
import com.example.customer.exception.SubmissionUncertainException;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerOperationsTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CustomerRepository repository = mock(CustomerRepository.class);
    private final CustomerCipher cipher = new CustomerCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final CustomerOperations operations = new CustomerOperations(jdbc, new TransactionTemplate(manager),
            repository, cipher, json);
    private final CustomerRequests.Create create = new CustomerRequests.Create("Nome", "12345678901",
            LocalDate.of(2000, 2, 29), "11912345678", "Feminino");

    CustomerOperationsTest() {
        when(manager.getTransaction(any())).thenAnswer(x -> new SimpleTransactionStatus());
    }

    @Test
    void encryptsPendingRequestAndUsesSubject() throws Exception {
        when(jdbc.queryForObject(contains("pg_get_serial_sequence"), eq(Long.class))).thenReturn(7L);
        var result = operations.submit("CREATE", null, create, "owner");
        var args = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(contains("INSERT INTO customer_operations"), eq(result.operationId()),
                eq("owner"), eq("CREATE"), eq(7L), args.capture());
        assertEquals(7L, result.id());
        assertEquals("Cadastro em andamento. Em alguns instantes será concluído e poderá consultar",
                result.message());
        String encrypted = (String) args.getValue();
        assertFalse(encrypted.contains(create.cpf()));
        assertEquals(create, json.readValue(cipher.decrypt(encrypted, result.operationId().toString()),
                CustomerRequests.Create.class));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(encrypted, UUID.randomUUID().toString()));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> operations.submit("CREATE", null, create, " "));
    }

    @Test
    void uncertainCommitReturnsLookupIdentifier() {
        doThrow(new org.springframework.transaction.TransactionSystemException("uncertain"))
                .when(manager).commit(any());
        var ex = assertThrows(SubmissionUncertainException.class,
                () -> operations.submit("CREATE", null, create, "owner"));
        assertNotNull(ex.operationId());
    }

    @Test
    void operationLookupIsRestrictedToSubject() {
        UUID id = UUID.randomUUID();
        when(jdbc.query(anyString(), any(RowMapper.class), eq(id), eq("other"))).thenReturn(List.of());
        assertThrows(CustomerException.class, () -> operations.get(id, "other"));
        verify(jdbc).query(contains("WHERE id=? AND subject=?"), any(RowMapper.class), eq(id), eq("other"));
    }

    @Test
    void duplicateIsDefinitiveAndDoesNotAdvanceCacheGeneration() throws Exception {
        UUID id = UUID.randomUUID();
        stubPending(id, "CREATE", 7L, cipher.encrypt(json.writeValueAsString(create), id.toString()), "PENDING");
        when(repository.createIfAbsent(7L, create)).thenReturn(Optional.empty());
        operations.process(id);
        verify(jdbc).update(argThat(sql -> sql.contains("status='FAILED'")
                && sql.contains("audit_status='PENDING'")), eq("CPF_DUPLICADO"), eq(id));
        verify(jdbc, never()).update(contains("generation=generation+1"));
        verify(manager).commit(any());
    }

    @Test
    void successfulWriteAndStatusCommitTogether() throws Exception {
        UUID id = UUID.randomUUID();
        stubPending(id, "CREATE", 7L, cipher.encrypt(json.writeValueAsString(create), id.toString()), "PENDING");
        var customer = new Customer(7, create.nome(), create.cpf(), create.dataNascimento(), create.telefone(),
                create.sexo(), CustomerStatus.ATIVO, OffsetDateTime.now());
        when(repository.createIfAbsent(7L, create)).thenReturn(Optional.of(customer));
        when(jdbc.update(contains("generation=generation+1"))).thenReturn(1);
        operations.process(id);
        verify(jdbc).update(contains("status='SUCCEEDED'"), eq(7L), eq(id));
        verify(manager).commit(any());
    }

    @Test
    void processesLegacyCreateWithoutReservedId() throws Exception {
        UUID id = UUID.randomUUID();
        stubPending(id, "CREATE", null, cipher.encrypt(json.writeValueAsString(create), id.toString()), "PENDING");
        var customer = new Customer(7, create.nome(), create.cpf(), create.dataNascimento(), create.telefone(),
                create.sexo(), CustomerStatus.ATIVO, OffsetDateTime.now());
        when(repository.createIfAbsent(create)).thenReturn(Optional.of(customer));
        when(jdbc.update(contains("generation=generation+1"))).thenReturn(1);

        operations.process(id);

        verify(repository).createIfAbsent(create);
        verify(jdbc).update(contains("status='SUCCEEDED'"), eq(7L), eq(id));
    }

    @Test
    void processesPreviouslyAcceptedLegacySexValue() throws Exception {
        UUID id = UUID.randomUUID();
        var legacy = new CustomerRequests.Create(create.nome(), create.cpf(), create.dataNascimento(),
                create.telefone(), "Outro");
        stubPending(id, "CREATE", 7L, cipher.encrypt(json.writeValueAsString(legacy), id.toString()), "PENDING");
        var customer = new Customer(7, legacy.nome(), legacy.cpf(), legacy.dataNascimento(), legacy.telefone(),
                legacy.sexo(), CustomerStatus.ATIVO, OffsetDateTime.now());
        when(repository.createIfAbsent(7L, legacy)).thenReturn(Optional.of(customer));
        when(jdbc.update(contains("generation=generation+1"))).thenReturn(1);

        operations.process(id);

        verify(repository).createIfAbsent(7L, legacy);
        verify(jdbc).update(contains("status='SUCCEEDED'"), eq(7L), eq(id));
    }

    @Test
    void redeliveryDoesNotRepeatCompletedWrite() throws Exception {
        UUID id = UUID.randomUUID();
        stubPending(id, "CREATE", null, null, "SUCCEEDED");
        operations.process(id);
        verifyNoInteractions(repository);
        verify(jdbc, never()).update(contains("generation=generation+1"));
    }

    @Test
    void missingUpdateIsDefinitive() throws Exception {
        UUID id = UUID.randomUUID();
        var update = new CustomerRequests.Update("Nome", LocalDate.of(2000, 2, 29),
                "11912345678", "Feminino", CustomerStatus.INATIVO);
        stubPending(id, "UPDATE", 99L, cipher.encrypt(json.writeValueAsString(update), id.toString()), "PENDING");
        when(repository.update(99L, update)).thenReturn(Optional.empty());
        operations.process(id);
        verify(jdbc).update(contains("status='FAILED'"), eq("CLIENTE_NAO_ENCONTRADO"), eq(id));
        verify(jdbc, never()).update(contains("generation=generation+1"));
    }

    @Test
    void wrongKeyOrTamperingRollsBackInsteadOfWriting() throws Exception {
        UUID id = UUID.randomUUID();
        stubPending(id, "CREATE", null, cipher.encrypt(json.writeValueAsString(create), "other"), "PENDING");
        assertThrows(IllegalStateException.class, () -> operations.process(id));
        verifyNoInteractions(repository);
        verify(manager).rollback(any());
    }

    @Test
    void rejectsAuthenticatedEventWhenItDoesNotMatchPersistedOperation() throws Exception {
        UUID id = UUID.randomUUID();
        String payload = cipher.encrypt(json.writeValueAsString(create), id.toString());
        stubPending(id, "CREATE", null, payload, "PENDING");
        var forged = new CustomerWriteEvent(id, "UPDATE", 99L, payload);
        assertThrows(IllegalStateException.class, () -> operations.process(forged));
        verifyNoInteractions(repository);
        verify(manager).rollback(any());
    }

    @Test
    void failedDomainWriteRollsBackOperation() throws Exception {
        UUID id = UUID.randomUUID();
        stubPending(id, "CREATE", 7L, cipher.encrypt(json.writeValueAsString(create), id.toString()), "PENDING");
        when(repository.createIfAbsent(7L, create)).thenThrow(new DataAccessResourceFailureException("database"));
        assertThrows(DataAccessResourceFailureException.class, () -> operations.process(id));
        verify(manager).rollback(any());
        verify(manager, never()).commit(any());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubPending(UUID id, String type, Long target, String payload, String status) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn(type);
        when(rs.getObject(2, Long.class)).thenReturn(target);
        when(rs.getString(3)).thenReturn(payload);
        when(rs.getString(4)).thenReturn(status);
        when(jdbc.query(contains("FOR UPDATE"), any(RowMapper.class), eq(id))).thenAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });
    }
}
