package com.example.customer;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/customers")
@Validated
class CustomerController {
    private final CustomerService service;

    CustomerController(CustomerService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Customer create(@Valid @RequestBody CustomerRequests.Create request) {
        return service.create(request);
    }

    @PutMapping("/{id}")
    Customer update(@PathVariable @Positive long id, @Valid @RequestBody CustomerRequests.Update request) {
        return service.update(id, request);
    }

    @GetMapping
    List<Customer> list(@RequestParam(required = false) String status) {
        if (status == null) {
            return service.list(null);
        }
        CustomerStatus parsed;
        try {
            parsed = CustomerStatus.valueOf(status);
        } catch (IllegalArgumentException ex) {
            throw new CustomerException("DADOS_INVALIDOS", 400);
        }
        return service.list(parsed);
    }

    @PostMapping("/consultas")
    Customer findByCpf(@Valid @RequestBody CustomerRequests.Lookup request) {
        return service.findByCpf(request.cpf());
    }
}
