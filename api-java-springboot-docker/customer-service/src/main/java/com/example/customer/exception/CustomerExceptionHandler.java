package com.example.customer.exception;

import jakarta.validation.ConstraintViolationException;
import jakarta.servlet.http.HttpServletRequest;
import com.example.customer.audit.CustomerAuditContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.transaction.TransactionException;

@RestControllerAdvice
class CustomerExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(CustomerExceptionHandler.class);

    record ErrorResponse(String codigo, String mensagem, Boolean gravacaoConfirmada, Long customerId) {
    }

    record ValidationErrorResponse(String mensagem) {}

    @ExceptionHandler(CustomerException.class)
    ResponseEntity<ErrorResponse> customer(CustomerException ex) {
        String message = switch (ex.code()) {
            case "CPF_DUPLICADO" -> "CPF ja cadastrado.";
            case "CADASTRO_INATIVO" -> "Cadastro inativo.";
            case "DADOS_INVALIDOS" -> "Dados informados invalidos.";
            case "OPERACAO_NAO_ENCONTRADA" -> "Operacao nao encontrada.";
            default -> "Cliente nao encontrado.";
        };
        return ResponseEntity.status(ex.status()).body(new ErrorResponse(ex.code(), message, null, null));
    }

    record UncertainResponse(String codigo, String mensagem, java.util.UUID operationId, String consulta) {}

    @ExceptionHandler(SubmissionUncertainException.class)
    ResponseEntity<UncertainResponse> uncertain(SubmissionUncertainException ex, HttpServletRequest request) {
        request.setAttribute(CustomerAuditContext.OPERATION_ID, ex.operationId());
        log.error("Customer operation acceptance could not be confirmed");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new UncertainResponse(
                "CONFIRMACAO_INCERTA", "A operacao pode ter sido aceita; consulte antes de repetir.",
                ex.operationId(), "/customers/operations/" + ex.operationId()));
    }

    @ExceptionHandler(AuditUnavailableException.class)
    ResponseEntity<ErrorResponse> audit(AuditUnavailableException ex) {
        log.error("Customer audit unavailable; committed={}", ex.committed());
        String message = ex.committed()
                ? "Gravacao confirmada no PostgreSQL, mas auditoria no MongoDB nao confirmada. Nao repita sem verificar."
                : "Consulta realizada, mas auditoria no MongoDB nao confirmada.";
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("AUDITORIA_INDISPONIVEL", message, ex.committed(), ex.customerId()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, ConstraintViolationException.class})
    ResponseEntity<ValidationErrorResponse> invalid(Exception ex) {
        String field = null;
        if (ex instanceof MethodArgumentNotValidException validation) {
            field = validation.getBindingResult().getFieldErrors().stream()
                    .map(org.springframework.validation.FieldError::getField)
                    .findFirst().orElse(null);
        } else if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
            field = mismatch.getName();
        } else if (ex instanceof ConstraintViolationException violation) {
            field = violation.getConstraintViolations().stream()
                    .map(error -> error.getPropertyPath().toString())
                    .findFirst().orElse(null);
        } else if (ex instanceof HttpMessageNotReadableException unreadable) {
            field = jsonField(unreadable);
        }
        String message = switch (field == null ? "" : field) {
            case "nome" -> "Nome Inválido";
            case "dataNascimento" -> "Data Nascimento Inválido";
            case "telefone" -> "Telefone Inválido";
            case "sexo" -> "Sexo Inválido";
            case "status" -> "Status Inválido";
            case "cpf" -> "CPF Inválido";
            default -> "Dados Inválidos";
        };
        return ResponseEntity.badRequest().body(new ValidationErrorResponse(message));
    }

    private static String jsonField(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
                return mapping.getPath().get(mapping.getPath().size() - 1).getFieldName();
            }
        }
        return null;
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorResponse> database(RuntimeException ex) {
        log.error("Customer database operation failed");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ErrorResponse(
                "BANCO_INDISPONIVEL", "Falha no banco; o resultado da gravacao pode ser desconhecido.", null, null));
    }
}
