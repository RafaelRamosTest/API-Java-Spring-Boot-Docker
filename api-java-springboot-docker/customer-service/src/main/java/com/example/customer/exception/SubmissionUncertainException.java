package com.example.customer.exception;

import java.util.UUID;

/** Representa uma submissão cujo resultado no banco não pôde ser confirmado. */
public class SubmissionUncertainException extends RuntimeException {
    private final UUID operationId;

    /** Preserva o ID para consulta posterior e a causa para diagnóstico interno. */
    public SubmissionUncertainException(UUID operationId, RuntimeException cause) {
        super(cause);
        this.operationId = operationId;
    }

    /** Retorna o ID necessário para consultar a operação antes de repetir a solicitação. */
    public UUID operationId() {
        return operationId;
    }
}
