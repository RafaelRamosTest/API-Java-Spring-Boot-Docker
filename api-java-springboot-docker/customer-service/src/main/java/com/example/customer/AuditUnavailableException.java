package com.example.customer;

class AuditUnavailableException extends RuntimeException {
    private final Long customerId;
    private final boolean committed;

    AuditUnavailableException(Long customerId, boolean committed) {
        this.customerId = customerId;
        this.committed = committed;
    }

    Long customerId() {
        return customerId;
    }

    boolean committed() {
        return committed;
    }
}
