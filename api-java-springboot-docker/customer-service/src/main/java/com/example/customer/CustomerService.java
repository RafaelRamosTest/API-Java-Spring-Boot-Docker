package com.example.customer;

import com.mongodb.MongoException;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class CustomerService {
    private final CustomerRepository repository;
    private final CustomerAudit audit;
    private final TransactionTemplate transactions;

    CustomerService(CustomerRepository repository, CustomerAudit audit, TransactionTemplate transactions) {
        this.repository = repository;
        this.audit = audit;
        this.transactions = transactions;
    }

    Customer create(CustomerRequests.Create request) {
        Customer customer;
        try {
            customer = transactions.execute(status -> repository.create(request));
        } catch (DuplicateKeyException ex) {
            if (repository.findByCpf(request.cpf()).isPresent()) {
                throw new CustomerException("CPF_DUPLICADO", 409);
            }
            throw ex;
        }
        audit("CREATE", customer.id(), true);
        return customer;
    }

    Customer update(long id, CustomerRequests.Update request) {
        Customer customer = transactions.execute(status -> repository.update(id, request)
                .orElseThrow(() -> new CustomerException("CLIENTE_NAO_ENCONTRADO", 404)));
        audit("UPDATE", customer.id(), true);
        return customer;
    }

    List<Customer> list(CustomerStatus status) {
        List<Customer> customers = repository.findAll(status);
        audit("LIST", null, false);
        return customers;
    }

    Customer findByCpf(String cpf) {
        Customer customer = repository.findByCpf(cpf)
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
