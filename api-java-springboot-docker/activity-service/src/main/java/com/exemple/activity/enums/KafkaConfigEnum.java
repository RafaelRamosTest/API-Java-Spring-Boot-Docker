package com.exemple.activity.enums;
public enum KafkaConfigEnum {

    ATIVIDADES("Fluxo de criação de atividades"),
    LOGS("Fluxo de telemetria e logs de consultas");

    private final String description;

    KafkaConfigEnum(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
