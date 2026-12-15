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

@Repository
public class CustomerRepository {
    private static final String COLUMNS = "id, nome, cpf, data_nascimento, telefone, sexo, status, data_criacao";
    private static final RowMapper<Customer> MAPPER = (rs, row) -> new Customer(
            rs.getLong("id"), rs.getString("nome"), rs.getString("cpf"),
            rs.getObject("data_nascimento", LocalDate.class), rs.getString("telefone"),
            rs.getString("sexo"), CustomerStatus.valueOf(rs.getString("status")),
            rs.getObject("data_criacao", OffsetDateTime.class));
    private final JdbcTemplate jdbc;

    CustomerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Customer create(CustomerRequests.Create request) {
        return jdbc.queryForObject("INSERT INTO customers (nome, cpf, data_nascimento, telefone, sexo, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ATIVO') RETURNING " + COLUMNS,
                MAPPER, request.nome(), request.cpf(), Date.valueOf(request.dataNascimento()),
                request.telefone(), request.sexo());
    }

    public Optional<Customer> createIfAbsent(CustomerRequests.Create request) {
        return jdbc.query("INSERT INTO customers (nome, cpf, data_nascimento, telefone, sexo, status) "
                        + "VALUES (?, ?, ?, ?, ?, 'ATIVO') ON CONFLICT (cpf) DO NOTHING RETURNING " + COLUMNS,
                MAPPER, request.nome(), request.cpf(), Date.valueOf(request.dataNascimento()),
                request.telefone(), request.sexo()).stream().findFirst();
    }

    public Optional<Customer> update(long id, CustomerRequests.Update request) {
        return jdbc.query("UPDATE customers SET nome = ?, data_nascimento = ?, telefone = ?, sexo = ?, status = ? "
                        + "WHERE id = ? RETURNING " + COLUMNS, MAPPER, request.nome(),
                Date.valueOf(request.dataNascimento()), request.telefone(), request.sexo(), request.status().name(), id)
                .stream().findFirst();
    }

    public List<Customer> findAll(CustomerStatus status) {
        if (status == null) {
            return jdbc.query("SELECT " + COLUMNS + " FROM customers ORDER BY id", MAPPER);
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM customers WHERE status = ? ORDER BY id",
                MAPPER, status.name());
    }

    public Optional<Customer> findByCpf(String cpf) {
        return jdbc.query("SELECT " + COLUMNS + " FROM customers WHERE cpf = ?", MAPPER, cpf)
                .stream().findFirst();
    }
}
