package com.example.customer.service;

import com.example.customer.audit.CustomerAudit;
import com.example.customer.cache.CustomerCache;
import com.example.customer.dto.CustomerRequests;
import com.example.customer.exception.AuditUnavailableException;
import com.example.customer.exception.CustomerException;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerServiceTest {
    private final CustomerRepository repository = mock(CustomerRepository.class);
    private final CustomerAudit audit = mock(CustomerAudit.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final CustomerCache cache = mock(CustomerCache.class);
    private final CustomerService service = new CustomerService(repository, audit, new TransactionTemplate(manager), cache);
    private final Customer customer = new Customer(42, "Nome", "12345678901",
            LocalDate.of(2000, 2, 29), "11912345678", "Feminino", CustomerStatus.ATIVO,
            OffsetDateTime.parse("2024-01-01T10:00:00Z"));
    private final CustomerRequests.Create create = new CustomerRequests.Create("Nome", "12345678901",
            LocalDate.of(2000, 2, 29), "11912345678", "Feminino");
    private final CustomerRequests.Update update = new CustomerRequests.Update("Nome", LocalDate.of(2000, 2, 29),
            "11912345678", "Feminino", CustomerStatus.INATIVO);

    @BeforeEach
    void setup() {
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
    }

    @Test
    void createCommitsBeforeAuditAndReturnsDatabaseValues() {
        when(repository.create(create)).thenReturn(customer);
        assertEquals(customer, service.create(create));
        var order = inOrder(manager, repository, audit);
        order.verify(manager).getTransaction(any());
        order.verify(repository).create(create);
        order.verify(manager).commit(any());
        order.verify(audit).record("CREATE", 42L);
    }

    @Test
    void duplicateIsConflictEvenWhenDatabaseRejectsConcurrentInsert() {
        when(repository.create(create)).thenThrow(new DuplicateKeyException("constraint"));
        when(repository.findByCpf(create.cpf())).thenReturn(Optional.of(customer));
        CustomerException ex = assertThrows(CustomerException.class, () -> service.create(create));
        assertEquals("CPF_DUPLICADO", ex.code());
        assertEquals(409, ex.status());
        verify(manager).rollback(any());
        verifyNoInteractions(audit);
    }

    @Test
    void unrelatedUniqueConstraintIsNotMisreportedAsDuplicateCpf() {
        when(repository.create(create)).thenThrow(new DuplicateKeyException("constraint"));
        when(repository.findByCpf(create.cpf())).thenReturn(Optional.empty());
        assertThrows(DuplicateKeyException.class, () -> service.create(create));
        verifyNoInteractions(audit);
    }

    @Test
    void failedAuditReportsAlreadyCommittedCreateAndUpdate() {
        when(repository.create(create)).thenReturn(customer);
        when(repository.update(42, update)).thenReturn(Optional.of(customer));
        doThrow(new DataAccessResourceFailureException("offline")).when(audit).record(anyString(), anyLong());
        AuditUnavailableException createError = assertThrows(AuditUnavailableException.class, () -> service.create(create));
        AuditUnavailableException updateError = assertThrows(AuditUnavailableException.class, () -> service.update(42, update));
        assertTrue(createError.committed());
        assertEquals(42L, createError.customerId());
        assertTrue(updateError.committed());
        verify(manager, times(2)).commit(any());
    }

    @Test
    void missingAndInactiveLookupAreDistinct() {
        when(cache.findByCpf("12345678901")).thenReturn(Optional.empty());
        assertEquals("CLIENTE_NAO_ENCONTRADO",
                assertThrows(CustomerException.class, () -> service.findByCpf("12345678901")).code());
        Customer inactive = new Customer(customer.id(), customer.nome(), customer.cpf(), customer.dataNascimento(),
                customer.telefone(), customer.sexo(), CustomerStatus.INATIVO, customer.dataCriacao());
        when(cache.findByCpf("12345678901")).thenReturn(Optional.of(inactive));
        assertEquals("CADASTRO_INATIVO",
                assertThrows(CustomerException.class, () -> service.findByCpf("12345678901")).code());
        verify(audit).record("CONSULT", 42L);
    }

    @Test
    void readsAndMissingUpdateAreHandled() {
        when(cache.findByCpf("12345678901")).thenReturn(Optional.of(customer));
        assertEquals(customer, service.findByCpf("12345678901"));
        assertEquals(customer, service.findByCpf("12345678901"));
        verify(audit, times(2)).record("CONSULT", customer.id());
        when(repository.update(1, update)).thenReturn(Optional.empty());
        assertEquals("CLIENTE_NAO_ENCONTRADO",
                assertThrows(CustomerException.class, () -> service.update(1, update)).code());
        verify(manager).rollback(any());
    }

    @Test
    void paginatedListReturnsTotalAndOnlyRequestedPage() {
        when(cache.page(CustomerStatus.ATIVO, 2)).thenReturn(new CustomerCache.Page(25L, List.of(customer)));

        var result = service.list(CustomerStatus.ATIVO, 2);

        assertEquals(25L, result.total());
        assertEquals(2, result.pagina());
        assertEquals(List.of(customer), result.cadastros());
        verify(cache).page(CustomerStatus.ATIVO, 2);
        verify(audit).record("LIST", null);
    }

    @Test
    void auditFailureOnReadIsNotPresentedAsSuccess() {
        when(cache.page(null, 1)).thenReturn(new CustomerCache.Page(1, List.of(customer)));
        doThrow(new DataAccessResourceFailureException("offline")).when(audit).record("LIST", null);
        AuditUnavailableException ex = assertThrows(AuditUnavailableException.class, () -> service.list(null, 1));
        assertFalse(ex.committed());
        assertNull(ex.customerId());
    }
}
