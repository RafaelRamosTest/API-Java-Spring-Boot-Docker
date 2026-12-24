package com.example.customer.service;

import com.example.customer.model.Customer;
import com.example.customer.exception.CustomerException;
import com.example.customer.repository.CustomerRepository;
import com.example.customer.dto.CustomerRequests;
import com.example.customer.crypto.CustomerCipher;
import com.example.customer.dto.CustomerWriteEvent;
import com.example.customer.exception.SubmissionUncertainException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Coordena a outbox e o processamento transacional de escritas assíncronas de clientes. */
@Service
public class CustomerOperations {
    /** Identificadores e mensagem devolvidos após registrar uma solicitação. */
    public record SubmissionResponse(Long id, String message, UUID operationId) {}
    /** Situação consultável da operação, incluindo código quando houver falha. */
    public record OperationResponse(UUID operationId, String status, Long customerId,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String codigo) {}
    /** Dados necessários para processar uma operação bloqueada no banco. */
    record Pending(UUID id, String type, Long customerId, String payload, String status) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CustomerRepository customers;
    private final CustomerCipher cipher;
    private final ObjectMapper json;

    /** Recebe os componentes de transação, persistência e proteção dos payloads. */
    public CustomerOperations(JdbcTemplate jdbc, TransactionTemplate transactions, CustomerRepository customers,
                       CustomerCipher cipher, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.customers = customers;
        this.cipher = cipher;
        this.json = json;
    }

    /** Registra a solicitação cifrada e reserva o ID de criação antes de retornar o acompanhamento. */
    public SubmissionResponse submit(String type, Long customerId, Object request, String subject) {
        requireSubject(subject);
        UUID id = UUID.randomUUID();
        String encrypted;
        try {
            encrypted = cipher.encrypt(json.writeValueAsString(request), id.toString());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to serialize customer request", ex);
        }
        Long requestedCustomerId = customerId;
        try {
            customerId = transactions.execute(tx -> {
                Long targetId = requestedCustomerId;
                if ("CREATE".equals(type)) {
                    targetId = jdbc.queryForObject(
                            "SELECT nextval(pg_get_serial_sequence('customers', 'id'))", Long.class);
                }
                jdbc.update(
                        "INSERT INTO customer_operations (id, subject, operation_type, target_id, payload) VALUES (?, ?, ?, ?, ?)",
                        id, subject, type, targetId, encrypted);
                return targetId;
            });
        } catch (DataAccessException | TransactionException ex) {
            throw new SubmissionUncertainException(id, ex);
        }
        String message = "CREATE".equals(type)
                ? "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar"
                : "Atualização em andamento. Em alguns instantes será concluído e poderá consultar";
        return new SubmissionResponse(customerId, message, id);
    }

    /** Consulta uma operação pelo ID e pelo subject, impedindo acesso a operações de outro usuário. */
    public OperationResponse get(UUID id, String subject) {
        requireSubject(subject);
        return jdbc.query("SELECT status, result_id, result_code FROM customer_operations WHERE id=? AND subject=?",
                (rs, n) -> new OperationResponse(id, rs.getString(1),
                        rs.getObject(2, Long.class), rs.getString(3)),
                id, subject).stream().findFirst()
                .orElseThrow(() -> new CustomerException("OPERACAO_NAO_ENCONTRADA", 404));
    }

    /** Processa uma operação pelo ID sem exigir um evento para comparação. */
    public void process(UUID id) {
        process(id, null);
    }

    /** Processa um evento e confere seus dados contra a operação armazenada. */
    public void process(CustomerWriteEvent event) {
        process(event.operationId(), event);
    }

    /** Bloqueia a operação e grava resultado e invalidação de cache na mesma transação. */
    private void process(UUID id, CustomerWriteEvent event) {
        transactions.executeWithoutResult(tx -> {
            var rows = jdbc.query("SELECT operation_type, target_id, payload, status FROM customer_operations WHERE id=? FOR UPDATE",
                    (rs, n) -> new Pending(id, rs.getString(1), rs.getObject(2, Long.class),
                            rs.getString(3), rs.getString(4)), id);
            if (rows.isEmpty() || !"PENDING".equals(rows.get(0).status())) {
                return;
            }
            Pending op = rows.get(0);
            if (event != null && (!java.util.Objects.equals(op.type(), event.type())
                    || !java.util.Objects.equals(op.customerId(), event.targetId())
                    || !java.util.Objects.equals(op.payload(), event.payload()))) {
                throw new IllegalStateException("Customer event does not match pending operation");
            }
            try {
                String plaintext = cipher.decrypt(op.payload(), id.toString());
                java.util.Optional<Customer> result;
                String failure;
                if ("CREATE".equals(op.type())) {
                    CustomerRequests.Create request = json.readValue(plaintext, CustomerRequests.Create.class);
                    result = op.customerId() == null
                            ? customers.createIfAbsent(request)
                            : customers.createIfAbsent(op.customerId(), request);
                    failure = "CPF_DUPLICADO";
                } else if ("UPDATE".equals(op.type())) {
                    result = customers.update(op.customerId(), json.readValue(plaintext, CustomerRequests.Update.class));
                    failure = "CLIENTE_NAO_ENCONTRADO";
                } else {
                    throw new IllegalStateException("Unknown customer operation type");
                }
                if (result.isPresent()) {
                    if (jdbc.update("UPDATE customer_cache_generation SET generation=generation+1 WHERE id=1") != 1) {
                        throw new IllegalStateException("Customer cache generation row missing");
                    }
                    jdbc.update("UPDATE customer_operations SET status='SUCCEEDED', result_id=?, payload=NULL, "
                            + "audit_status='PENDING', completed_at=now() WHERE id=?", result.get().id(), id);
                } else {
                    jdbc.update("UPDATE customer_operations SET status='FAILED', result_code=?, payload=NULL, "
                            + "audit_status='PENDING', completed_at=now() WHERE id=?", failure, id);
                }
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Invalid encrypted customer operation", ex);
            }
        });
    }

    /** Exige uma identidade não vazia para vincular e consultar operações com segurança. */
    private static void requireSubject(String subject) {
        if (subject == null || subject.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

}
