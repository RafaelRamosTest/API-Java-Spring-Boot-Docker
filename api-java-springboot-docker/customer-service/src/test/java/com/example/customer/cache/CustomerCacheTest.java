package com.example.customer.cache;

import com.example.customer.crypto.CustomerCipher;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerCacheTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CustomerRepository repository = mock(CustomerRepository.class);
    private final CustomerCipher cipher = new CustomerCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
    private final CustomerCache cache = new CustomerCache(redis, jdbc, repository, cipher,
            new ObjectMapper().registerModule(new JavaTimeModule()));
    private final Customer customer = new Customer(1, "Nome", "12345678901", LocalDate.of(2000, 1, 1),
            "11912345678", "Outro", CustomerStatus.ATIVO, OffsetDateTime.parse("2024-01-01T00:00:00Z"));

    CustomerCacheTest() {
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void cachesPagesAndCpfSeparatelyWithoutExposingPersonalData() {
        Map<String, String> entries = storeInMemory();
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L);
        when(repository.count(CustomerStatus.ATIVO)).thenReturn(12L);
        when(repository.findPage(CustomerStatus.ATIVO, 1, 10)).thenReturn(List.of(customer));
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.of(customer));

        assertEquals(new CustomerCache.Page(12, List.of(customer)), cache.page(CustomerStatus.ATIVO, 2));
        assertEquals(Optional.of(customer), cache.findByCpf(customer.cpf()));
        assertEquals(new CustomerCache.Page(12, List.of(customer)), cache.page(CustomerStatus.ATIVO, 2));
        assertEquals(Optional.of(customer), cache.findByCpf(customer.cpf()));

        verify(repository, times(1)).count(CustomerStatus.ATIVO);
        verify(repository, times(1)).findPage(CustomerStatus.ATIVO, 1, 10);
        verify(repository, times(1)).findByCpf(customer.cpf());
        assertEquals(2, entries.size());
        assertTrue(entries.containsKey("customer:page:v1:2:ATIVO:2"));
        for (var entry : entries.entrySet()) {
            assertFalse(entry.getKey().contains(customer.cpf()));
            assertFalse(entry.getValue().contains(customer.cpf()));
            assertTrue(cipher.decrypt(entry.getValue(), entry.getKey()).contains(customer.cpf()));
            assertThrows(IllegalStateException.class, () -> cipher.decrypt(entry.getValue(), "other-key"));
        }
    }

    @Test
    void separatesPagesAndFilters() {
        storeInMemory();
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(repository.count(any())).thenReturn(21L);
        when(repository.findPage(any(), anyInt(), eq(10))).thenReturn(List.of(customer));

        cache.page(null, 1);
        cache.page(null, 2);
        cache.page(CustomerStatus.ATIVO, 1);
        cache.page(null, 1);

        verify(repository).findPage(null, 0, 10);
        verify(repository).findPage(null, 1, 10);
        verify(repository).findPage(CustomerStatus.ATIVO, 0, 10);
        verify(repository, times(3)).count(any());
    }

    @Test
    void generationChangeInvalidatesBothQueries() {
        storeInMemory();
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L, 2L, 2L, 2L,
                3L, 3L, 3L, 3L);
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.of(customer));
        when(repository.findPage(null, 0, 10)).thenReturn(List.of(customer));

        cache.page(null, 1);
        cache.findByCpf(customer.cpf());
        cache.page(null, 1);
        cache.findByCpf(customer.cpf());

        verify(repository, times(2)).findPage(null, 0, 10);
        verify(repository, times(2)).findByCpf(customer.cpf());
    }

    @Test
    void retriesWhenGenerationChangesDuringRead() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L, 3L, 3L, 3L);
        when(repository.findPage(null, 0, 10)).thenReturn(List.of(customer));

        assertEquals(List.of(customer), cache.page(null, 1).cadastros());
        verify(values).get("customer:page:v1:2:ALL:1");
        verify(values).get("customer:page:v1:3:ALL:1");
        verify(repository, times(2)).findPage(null, 0, 10);
    }

    @Test
    void retriesCpfLookupWhenCustomerChangesDuringRead() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L, 3L, 3L, 3L);
        Customer updated = new Customer(customer.id(), "Atualizado", customer.cpf(), customer.dataNascimento(),
                customer.telefone(), customer.sexo(), customer.status(), customer.dataCriacao());
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.of(customer), Optional.of(updated));

        assertEquals(Optional.of(updated), cache.findByCpf(customer.cpf()));
        verify(repository, times(2)).findByCpf(customer.cpf());
    }

    @Test
    void redisFailureFallsBackForBothQueries() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("offline"));
        when(repository.findPage(null, 0, 10)).thenReturn(List.of(customer));
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.of(customer));

        assertEquals(List.of(customer), cache.page(null, 1).cadastros());
        assertEquals(Optional.of(customer), cache.findByCpf(customer.cpf()));
        verify(repository).findPage(null, 0, 10);
        verify(repository).findByCpf(customer.cpf());
    }

    @Test
    void forgedCacheValueFallsBackToDatabase() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(values.get(anyString())).thenReturn(cipher.encrypt("{}", "different-key"));
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.of(customer));
        assertEquals(Optional.of(customer), cache.findByCpf(customer.cpf()));
        verify(repository).findByCpf(customer.cpf());
    }

    @Test
    void redisWriteFailureDoesNotFailDatabaseLookup() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.of(customer));
        doThrow(new RedisConnectionFailureException("offline"))
                .when(values).set(anyString(), anyString(), any());

        assertEquals(Optional.of(customer), cache.findByCpf(customer.cpf()));
    }

    @Test
    void missingCpfIsNotCached() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(repository.findByCpf(customer.cpf())).thenReturn(Optional.empty());
        assertTrue(cache.findByCpf(customer.cpf()).isEmpty());
        assertTrue(cache.findByCpf(customer.cpf()).isEmpty());
        verify(repository, times(2)).findByCpf(customer.cpf());
        verify(values, never()).set(anyString(), anyString(), any());
    }

    private Map<String, String> storeInMemory() {
        Map<String, String> entries = new HashMap<>();
        when(values.get(anyString())).thenAnswer(invocation -> entries.get(invocation.getArgument(0)));
        doAnswer(invocation -> {
            entries.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(values).set(anyString(), anyString(), any());
        return entries;
    }
}
