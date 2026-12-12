package com.exemple.activity.exception;

public class KafkaConfirmationException extends DependencyUnavailableException {
    private final String operationId;
    public KafkaConfirmationException(String operationId, String activityId, Throwable cause) {
        super("Confirmação Kafka incerta", cause, activityId);
        this.operationId = operationId;
    }
    public String getOperationId() { return operationId; }
}
