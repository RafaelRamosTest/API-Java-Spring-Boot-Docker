package com.example.customer.cache;

import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import com.example.customer.crypto.CustomerCipher;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Cache de consultas de clientes, com dados cifrados e PostgreSQL como fonte de verdade. */
@Component
public class CustomerCache {
    /** Agrupa resultados e total para armazenar uma página completa no cache. */
    public record Page(long total, List<Customer> cadastros) {}

    private static final Logger log = LoggerFactory.getLogger(CustomerCache.class);
    private static final int PAGE_SIZE = 10;
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final CustomerRepository customers;
    private final CustomerCipher cipher;
    private final ObjectMapper json;

    /** Recebe acesso ao cache, à geração de invalidação, aos dados e à serialização protegida. */
    public CustomerCache(StringRedisTemplate redis, JdbcTemplate jdbc, CustomerRepository customers,
                  CustomerCipher cipher, ObjectMapper json) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.customers = customers;
        this.cipher = cipher;
        this.json = json;
    }

    /** Consulta uma página e verifica a geração para evitar retornar cache invalidado durante a leitura. */
    public Page page(CustomerStatus status, int pagina) {
        for (int attempt = 0; attempt < 2; attempt++) {
            long generation = generation();
            String key = "customer:page:v1:" + generation + ":" + (status == null ? "ALL" : status.name())
                    + ":" + pagina;
            Page result = read(key, Page.class);
            if (result == null) {
                result = loadPage(status, pagina);
                write(key, result);
            }
            if (generation == generation()) {
                return result;
            }
        }
        return loadPage(status, pagina);
    }

    /** Busca por CPF sem expô-lo na chave Redis e verifica se houve invalidação concorrente. */
    public Optional<Customer> findByCpf(String cpf) {
        String identity = cipher.cacheCpfKey(cpf);
        for (int attempt = 0; attempt < 2; attempt++) {
            long generation = generation();
            String key = "customer:cpf:v1:" + generation + ":" + identity;
            Customer result = read(key, Customer.class);
            if (result == null) {
                result = customers.findByCpf(cpf).orElse(null);
                if (result != null) {
                    write(key, result);
                }
            }
            if (generation == generation()) {
                return Optional.ofNullable(result);
            }
        }
        return customers.findByCpf(cpf);
    }

    /** Consulta total e registros no banco, convertendo a página da API para índice iniciado em zero. */
    private Page loadPage(CustomerStatus status, int pagina) {
        return new Page(customers.count(status), customers.findPage(status, pagina - 1, PAGE_SIZE));
    }

    /** Lê a geração compartilhada no banco para identificar entradas de cache antigas. */
    private long generation() {
        Long value = jdbc.queryForObject("SELECT generation FROM customer_cache_generation WHERE id=1", Long.class);
        if (value == null) {
            throw new IllegalStateException("Customer cache generation row missing");
        }

        return value;
    }

    /** Avança a geração para que consultas posteriores não reutilizem entradas antigas. */
    public void invalidate() {
        if (jdbc.update("UPDATE customer_cache_generation SET generation=generation+1 WHERE id=1") != 1) {
            throw new IllegalStateException("Customer cache generation row missing");
        }
    }

    /** Lê e decifra uma entrada; falhas no Redis ou no conteúdo permitem consultar o banco. */
    private <T> T read(String key, Class<T> type) {
        try {
            String encrypted = redis.opsForValue().get(key);
            if (encrypted == null) return null;
            return json.readValue(cipher.decrypt(encrypted, key), type);
        } catch (DataAccessException | IllegalStateException | JsonProcessingException ex) {
            log.warn("Customer cache read unavailable or invalid; using PostgreSQL");
            return null;
        }
    }

    /** Serializa e cifra uma entrada temporária sem impedir a consulta quando o cache falha. */
    private void write(String key, Object value) {
        try {
            redis.opsForValue().set(key, cipher.encrypt(json.writeValueAsString(value), key), Duration.ofMinutes(5));
        } catch (DataAccessException | JsonProcessingException ex) {
            log.warn("Customer cache write unavailable; using PostgreSQL");
        }
    }
}
