package com.example.customer.exception;

import java.util.UUID;

public class SubmissionUncertainException extends RuntimeException {
    private final UUID operationId;

    public SubmissionUncertainException(UUID operationId, RuntimeException cause) {
        super(cause);
        this.operationId = operationId;
    }

    public UUID operationId() {
        return operationId;
    }
}
