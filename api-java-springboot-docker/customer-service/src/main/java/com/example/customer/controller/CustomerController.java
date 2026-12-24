package com.example.customer.controller;

import com.example.customer.dto.CustomerRequests;
import com.example.customer.audit.CustomerAuditContext;
import com.example.customer.exception.CustomerException;
import com.example.customer.model.Customer;
import com.example.customer.model.CustomerStatus;
import com.example.customer.service.CustomerOperations;
import com.example.customer.service.CustomerService;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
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
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import java.util.Locale;

/** Expõe as operações HTTP de clientes e encaminha escritas para processamento assíncrono. */
@RestController
@RequestMapping("/customers")
@Validated
class CustomerController {
    private final CustomerService service;
    private final CustomerOperations operations;

    /** Recebe os serviços de consulta e de acompanhamento das operações assíncronas. */
    CustomerController(CustomerService service, CustomerOperations operations) {
        this.service = service;
        this.operations = operations;
    }

    /** Valida e registra uma criação; o ID da operação permite acompanhar sua conclusão. */
    @PostMapping
    @ResponseStatus(HttpStatus.OK)
    CustomerOperations.SubmissionResponse create(@Valid @RequestBody CustomerRequests.CreateInput request,
                                                 @AuthenticationPrincipal Jwt jwt, HttpServletRequest http) {
        var result = operations.submit("CREATE", null, request.toOperation(), jwt.getSubject());
        http.setAttribute(CustomerAuditContext.OPERATION_ID, result.operationId());
        return result;
    }

    /** Registra uma alteração associada ao usuário autenticado para processamento posterior. */
    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.OK)
    CustomerOperations.SubmissionResponse update(@PathVariable @Positive long id,
            @Valid @RequestBody CustomerRequests.UpdateInput request, @AuthenticationPrincipal Jwt jwt,
            HttpServletRequest http) {
        var result = operations.submit("UPDATE", id, request.toOperation(), jwt.getSubject());
        http.setAttribute(CustomerAuditContext.OPERATION_ID, result.operationId());
        return result;
    }

    /** Consulta apenas uma operação pertencente ao subject autenticado. */
    @GetMapping("/operations/{operationId}")
    CustomerOperations.OperationResponse operation(@PathVariable java.util.UUID operationId,
                                                     @AuthenticationPrincipal Jwt jwt) {
        return operations.get(operationId, jwt.getSubject());
    }

    /** Lista clientes por página, normalizando o status para aceitar diferentes capitalizações. */
    @GetMapping
    CustomerService.CustomerPage list(@RequestParam(required = false) String status,
                                      @RequestParam(defaultValue = "1") @Positive int pagina) {
        if (status == null) {
            return service.list(null, pagina);
        }
        CustomerStatus parsed;
        try {
            parsed = CustomerStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new CustomerException("DADOS_INVALIDOS", 400);
        }
        return service.list(parsed, pagina);
    }

    /** Consulta um cliente pelo CPF validado sem colocá-lo na URL. */
    @PostMapping("/consultas")
    Customer findByCpf(@Valid @RequestBody CustomerRequests.Lookup request) {
        return service.findByCpf(request.cpf());
    }
}
