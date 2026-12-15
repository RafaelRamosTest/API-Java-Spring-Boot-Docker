package com.example.customer.cache;

import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import com.example.customer.crypto.CustomerCipher;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class CustomerCache {
    private static final Logger log = LoggerFactory.getLogger(CustomerCache.class);
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final CustomerRepository customers;
    private final CustomerCipher cipher;
    private final ObjectMapper json;

    public CustomerCache(StringRedisTemplate redis, JdbcTemplate jdbc, CustomerRepository customers,
                  CustomerCipher cipher, ObjectMapper json) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.customers = customers;
        this.cipher = cipher;
        this.json = json;
    }

    public List<Customer> list(CustomerStatus status) {
        for (int attempt = 0; attempt < 2; attempt++) {
            long generation = generation();
            String key = "customer:list:v1:" + generation + ":" + (status == null ? "ALL" : status.name());
            List<Customer> result = read(key);
            if (result == null) {
                result = customers.findAll(status);
                write(key, result);
            }
            if (generation == generation()) {
                return result;
            }
        }
        return customers.findAll(status);
    }

    private long generation() {
        Long value = jdbc.queryForObject("SELECT generation FROM customer_cache_generation WHERE id=1", Long.class);
        if (value == null) {
            throw new IllegalStateException("Customer cache generation row missing");
        }

        return value;
    }

    public void invalidate() {
        if (jdbc.update("UPDATE customer_cache_generation SET generation=generation+1 WHERE id=1") != 1) {
            throw new IllegalStateException("Customer cache generation row missing");
        }
    }

    private List<Customer> read(String key) {
        try {
            String encrypted = redis.opsForValue().get(key);
            if (encrypted == null) return null;
            return json.readValue(cipher.decrypt(encrypted, key), new TypeReference<List<Customer>>() {});
        } catch (DataAccessException | IllegalStateException | JsonProcessingException ex) {
            log.warn("Customer cache read unavailable or invalid; using PostgreSQL");
            return null;
        }
    }

    private void write(String key, List<Customer> customers) {
        try {
            redis.opsForValue().set(key, cipher.encrypt(json.writeValueAsString(customers), key), Duration.ofMinutes(5));
        } catch (DataAccessException | JsonProcessingException ex) {
            log.warn("Customer cache write unavailable; using PostgreSQL");
        }
    }
}
