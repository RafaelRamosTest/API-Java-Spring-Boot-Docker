package com.example.customer.exception;

/** Informa falha de auditoria e se a gravação principal já havia sido confirmada. */
public class AuditUnavailableException extends RuntimeException {
    private final Long customerId;
    private final boolean committed;

    /** Preserva o cliente e a situação da gravação para orientar a resposta HTTP. */
    public AuditUnavailableException(Long customerId, boolean committed) {
        this.customerId = customerId;
        this.committed = committed;
    }

    /** Retorna o cliente associado à falha, quando disponível. */
    public Long customerId() {
        return customerId;
    }

    /** Informa se a gravação principal foi confirmada antes da falha de auditoria. */
    public boolean committed() {
        return committed;
    }
}
