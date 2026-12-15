package com.example.customer.exception;

public class AuditUnavailableException extends RuntimeException {
    private final Long customerId;
    private final boolean committed;

    public AuditUnavailableException(Long customerId, boolean committed) {
        this.customerId = customerId;
        this.committed = committed;
    }

    public Long customerId() {
        return customerId;
    }

    public boolean committed() {
        return committed;
    }
}
