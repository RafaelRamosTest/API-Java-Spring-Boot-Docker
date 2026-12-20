package com.example.customer.repository;

import com.example.customer.dto.CustomerRequests;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import java.sql.Date;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerRepositoryTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CustomerRepository repository = new CustomerRepository(jdbc);

    @Test
    void createUsesDatabaseGeneratedValuesAndActiveStatus() {
        LocalDate date = LocalDate.of(2000, 2, 29);
        var request = new CustomerRequests.Create("Nome", "12345678901", date, "11912345678", "Feminino");
        Customer expected = new Customer(3, request.nome(), request.cpf(), date, request.telefone(), request.sexo(),
                CustomerStatus.ATIVO, OffsetDateTime.parse("2024-01-01T00:00:00Z"));
        when(jdbc.queryForObject(anyString(), any(RowMapper.class), any(), any(), any(), any(), any()))
                .thenReturn(expected);
        assertSame(expected, repository.create(request));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), any(RowMapper.class), eq("Nome"), eq("12345678901"),
                eq(Date.valueOf(date)), eq("11912345678"), eq("Feminino"));
        assertTrue(sql.getValue().contains("'ATIVO'"));
        assertTrue(sql.getValue().contains("RETURNING id,"));
        assertFalse(sql.getValue().contains("(id,"));
        assertFalse(sql.getValue().contains("data_criacao)"));
    }

    @Test
    void updateDoesNotChangeCpfOrDatabaseGeneratedFields() {
        var request = new CustomerRequests.Update("Nome", LocalDate.of(2000, 2, 29),
                "11912345678", "Feminino", CustomerStatus.INATIVO);
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());
        assertTrue(repository.update(1, request).isEmpty());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("Nome"), eq(Date.valueOf(request.dataNascimento())),
                eq(request.telefone()), eq(request.sexo()), eq("INATIVO"), eq(1L));
        String setClause = sql.getValue().substring(sql.getValue().indexOf(" SET "), sql.getValue().indexOf(" WHERE "));
        assertFalse(setClause.contains("cpf"));
        assertFalse(setClause.contains("id"));
        assertFalse(setClause.contains("data_criacao"));
    }

    @Test
    void mapsActualDatabaseIdentityAndTimestamp() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        OffsetDateTime timestamp = OffsetDateTime.parse("2024-04-20T12:34:56Z");
        when(rs.getLong("id")).thenReturn(123L);
        when(rs.getString("nome")).thenReturn("Nome");
        when(rs.getString("cpf")).thenReturn("12345678901");
        when(rs.getObject("data_nascimento", LocalDate.class)).thenReturn(LocalDate.of(2000, 2, 29));
        when(rs.getString("telefone")).thenReturn("11912345678");
        when(rs.getString("sexo")).thenReturn("Feminino");
        when(rs.getString("status")).thenReturn("ATIVO");
        when(rs.getObject("data_criacao", OffsetDateTime.class)).thenReturn(timestamp);
        when(jdbc.query(anyString(), any(RowMapper.class), eq("12345678901")))
                .thenAnswer(invocation -> {
                    RowMapper<Customer> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0));
                });
        Customer result = repository.findByCpf("12345678901").orElseThrow();
        assertEquals(123, result.id());
        assertEquals(timestamp, result.dataCriacao());
        assertEquals(CustomerStatus.ATIVO, result.status());
    }

    @Test
    void countsFilteredCustomersAndReturnsOnlyRequestedPage() {
        when(jdbc.queryForObject("SELECT count(*) FROM customers WHERE status = ?", Long.class, "INATIVO"))
                .thenReturn(15L);
        assertEquals(15L, repository.count(CustomerStatus.INATIVO));

        when(jdbc.query(anyString(), any(RowMapper.class), eq("INATIVO"), eq(10), eq(20L)))
                .thenReturn(List.of());
        assertTrue(repository.findPage(CustomerStatus.INATIVO, 2, 10).isEmpty());

        verify(jdbc).query(contains("WHERE status = ? ORDER BY id LIMIT ? OFFSET ?"),
                any(RowMapper.class), eq("INATIVO"), eq(10), eq(20L));
    }
}
