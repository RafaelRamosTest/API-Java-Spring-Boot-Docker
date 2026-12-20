package com.example.customer.service;

import com.example.customer.audit.CustomerAudit;
import com.example.customer.cache.CustomerCache;
import com.example.customer.dto.CustomerRequests;
import com.example.customer.exception.AuditUnavailableException;
import com.example.customer.exception.CustomerException;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.repository.CustomerRepository;
import com.mongodb.MongoException;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CustomerService {
    public record CustomerPage(long total, int pagina, List<Customer> cadastros) {}

    private final CustomerRepository repository;
    private final CustomerAudit audit;
    private final TransactionTemplate transactions;
    private final CustomerCache cache;

    CustomerService(CustomerRepository repository, CustomerAudit audit, TransactionTemplate transactions, CustomerCache cache) {
        this.repository = repository;
        this.audit = audit;
        this.transactions = transactions;
        this.cache = cache;
    }

    public Customer create(CustomerRequests.Create request) {
        Customer customer;
        try {
            customer = transactions.execute(status -> {
                Customer created = repository.create(request);
                cache.invalidate();
                return created;
            });
        } catch (DuplicateKeyException ex) {
            if (repository.findByCpf(request.cpf()).isPresent()) {
                throw new CustomerException("CPF_DUPLICADO", 409);
            }
            throw ex;
        }
        audit("CREATE", customer.id(), true);
        return customer;
    }

    public Customer update(long id, CustomerRequests.Update request) {
        Customer customer = transactions.execute(status -> {
            Customer updated = repository.update(id, request)
                    .orElseThrow(() -> new CustomerException("CLIENTE_NAO_ENCONTRADO", 404));
            cache.invalidate();
            return updated;
        });
        audit("UPDATE", customer.id(), true);
        return customer;
    }

    public CustomerPage list(CustomerStatus status, int pagina) {
        var page = cache.page(status, pagina);
        audit("LIST", null, false);
        return new CustomerPage(page.total(), pagina, page.cadastros());
    }

    public Customer findByCpf(String cpf) {
        Customer customer = cache.findByCpf(cpf)
                .orElseThrow(() -> new CustomerException("CLIENTE_NAO_ENCONTRADO", 404));
        audit("CONSULT", customer.id(), false);
        if (customer.status() == CustomerStatus.INATIVO) {
            throw new CustomerException("CADASTRO_INATIVO", 409);
        }
        return customer;
    }

    private void audit(String operation, Long id, boolean committed) {
        try {
            audit.record(operation, id);
        } catch (DataAccessException | MongoException ex) {
            throw new AuditUnavailableException(id, committed);
        }
    }
}
