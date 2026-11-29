package com.exemple.activity.exception;

import com.exemple.activity.logging.CorrelationContext;
import org.slf4j.MDC;

public record ApiError(int status, String error, String message, String correlationId) {

    public static ApiError of(int status, String error, String message) {
        return new ApiError(status, error, message, MDC.get(CorrelationContext.MDC_KEY));
    }
}
