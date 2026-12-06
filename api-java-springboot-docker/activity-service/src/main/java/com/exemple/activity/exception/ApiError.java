package com.exemple.activity.exception;

import com.exemple.activity.logging.CorrelationContext;
import org.slf4j.MDC;

/** Representa o corpo padronizado de uma resposta de erro HTTP. */
public record ApiError(int status, String error, String message, String correlationId) {

    /** Cria um erro incluindo o identificador de correlação presente no MDC da thread. */
    public static ApiError of(int status, String error, String message) {
        return new ApiError(status, error, message, MDC.get(CorrelationContext.MDC_KEY));
    }
}
