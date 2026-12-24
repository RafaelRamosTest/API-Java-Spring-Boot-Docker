package com.example.customer.repository;

import com.example.customer.dto.CustomerRequests;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Executa as consultas e gravações de clientes no PostgreSQL. */
@Repository
public class CustomerRepository {
    private static final String COLUMNS = "id, nome, cpf, data_nascimento, telefone, sexo, status, data_criacao";
    private static final RowMapper<Customer> MAPPER = (rs, row) -> new Customer(
            rs.getLong("id"), rs.getString("nome"), rs.getString("cpf"),
            rs.getObject("data_nascimento", LocalDate.class), rs.getString("telefone"),
            rs.getString("sexo"), CustomerStatus.valueOf(rs.getString("status")),
            rs.getObject("data_criacao", OffsetDateTime.class));
    private final JdbcTemplate jdbc;

    /** Recebe o acesso JDBC usado nas operações parametrizadas. */
    CustomerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Insere um cliente como ativo e retorna os dados gerados pelo banco. */
    public Customer create(CustomerRequests.Create request) {
        return jdbc.queryForObject("INSERT INTO customers (nome, cpf, data_nascimento, telefone, sexo, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ATIVO') RETURNING " + COLUMNS,
                MAPPER, request.nome(), request.cpf(), Date.valueOf(request.dataNascimento()),
                request.telefone(), request.sexo());
    }

    /** Insere com ID previamente reservado e retorna vazio quando o CPF já existe. */
    public Optional<Customer> createIfAbsent(long id, CustomerRequests.Create request) {
        return jdbc.query("INSERT INTO customers (id, nome, cpf, data_nascimento, telefone, sexo, status) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'ATIVO') ON CONFLICT (cpf) DO NOTHING RETURNING " + COLUMNS,
                MAPPER, id, request.nome(), request.cpf(), Date.valueOf(request.dataNascimento()),
                request.telefone(), request.sexo()).stream().findFirst();
    }

    /** Insere com ID gerado pelo banco, preservando a compatibilidade com operações sem ID reservado. */
    public Optional<Customer> createIfAbsent(CustomerRequests.Create request) {
        return jdbc.query("INSERT INTO customers (nome, cpf, data_nascimento, telefone, sexo, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ATIVO') ON CONFLICT (cpf) DO NOTHING RETURNING " + COLUMNS,
                MAPPER, request.nome(), request.cpf(), Date.valueOf(request.dataNascimento()),
                request.telefone(), request.sexo()).stream().findFirst();
    }

    /** Atualiza os campos editáveis e retorna vazio se o cliente não existir. */
    public Optional<Customer> update(long id, CustomerRequests.Update request) {
        return jdbc.query("UPDATE customers SET nome = ?, data_nascimento = ?, telefone = ?, sexo = ?, status = ? "
                        + "WHERE id = ? RETURNING " + COLUMNS, MAPPER, request.nome(),
                Date.valueOf(request.dataNascimento()), request.telefone(), request.sexo(), request.status().name(), id)
                .stream().findFirst();
    }

    /** Conta clientes com filtro opcional para informar o total da paginação. */
    public long count(CustomerStatus status) {
        if (status == null) {
            Long count = jdbc.queryForObject("SELECT count(*) FROM customers", Long.class);
            return count == null ? 0 : count;
        }
        Long count = jdbc.queryForObject("SELECT count(*) FROM customers WHERE status = ?", Long.class,
                status.name());
        return count == null ? 0 : count;
    }

    /** Busca uma página ordenada por ID, aplicando o status quando informado. */
    public List<Customer> findPage(CustomerStatus status, int page, int pageSize) {
        long offset = (long) page * pageSize;
        if (status == null) {
            return jdbc.query("SELECT " + COLUMNS + " FROM customers ORDER BY id LIMIT ? OFFSET ?",
                    MAPPER, pageSize, offset);
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM customers WHERE status = ? ORDER BY id LIMIT ? OFFSET ?",
                MAPPER, status.name(), pageSize, offset);
    }

    /** Localiza um cliente pelo CPF, permitindo distinguir ausência de resultado. */
    public Optional<Customer> findByCpf(String cpf) {
        return jdbc.query("SELECT " + COLUMNS + " FROM customers WHERE cpf = ?", MAPPER, cpf)
                .stream().findFirst();
    }
}
