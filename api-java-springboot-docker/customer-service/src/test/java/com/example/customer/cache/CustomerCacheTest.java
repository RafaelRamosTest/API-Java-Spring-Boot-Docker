package com.example.customer.cache;

import com.example.customer.crypto.CustomerCipher;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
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
    void cacheEncryptsAndAuthenticatesValues() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L);
        when(repository.findAll(null)).thenReturn(List.of(customer));
        assertEquals(List.of(customer), cache.list(null));
        var payload = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(values).set(eq("customer:list:v1:2:ALL"), payload.capture(), any());
        assertFalse(payload.getValue().contains(customer.cpf()));
        assertTrue(cipher.decrypt(payload.getValue(), "customer:list:v1:2:ALL").contains(customer.cpf()));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(payload.getValue(), "other-key"));
    }

    @Test
    void retriesWhenWriteRacesWithCacheHit() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(2L, 3L, 3L, 3L);
        when(values.get("customer:list:v1:2:ALL")).thenReturn(cipher.encrypt("[]", "customer:list:v1:2:ALL"));
        when(repository.findAll(null)).thenReturn(List.of(customer));
        assertEquals(List.of(customer), cache.list(null));
        verify(values).get("customer:list:v1:3:ALL");
    }

    @Test
    void redisFailureFallsBackToDatabase() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(values.get(anyString())).thenThrow(new RedisConnectionFailureException("offline"));
        when(repository.findAll(null)).thenReturn(List.of(customer));
        assertEquals(List.of(customer), cache.list(null));
        verify(repository).findAll(null);
    }

    @Test
    void forgedCacheValueFallsBackToDatabase() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(values.get(anyString())).thenReturn(cipher.encrypt("[]", "different-key"));
        when(repository.findAll(null)).thenReturn(List.of(customer));
        assertEquals(List.of(customer), cache.list(null));
        verify(repository).findAll(null);
    }

    @Test
    void cachedCustomerCanBeReadWithoutDatabaseCustomerQuery() {
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(1L);
        when(repository.findAll(null)).thenReturn(List.of(customer));
        doAnswer(invocation -> {
            when(values.get(invocation.getArgument(0, String.class)))
                    .thenReturn(invocation.getArgument(1, String.class));
            return null;
        }).when(values).set(anyString(), anyString(), any());
        assertEquals(List.of(customer), cache.list(null));
        assertEquals(List.of(customer), cache.list(null));
        verify(repository, times(1)).findAll(null);
    }
}
