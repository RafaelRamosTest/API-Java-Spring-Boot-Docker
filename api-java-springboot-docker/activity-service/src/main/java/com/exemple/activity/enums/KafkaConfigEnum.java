package com.exemple.activity.enums;

/** Identifica os fluxos Kafka de atividades e de telemetria. */
public enum KafkaConfigEnum {

    ATIVIDADES("Fluxo de criação de atividades"),
    LOGS("Fluxo de telemetria e logs de consultas");

    private final String description;

    /**
     * Associa uma descrição ao fluxo.
     * @param description descrição legível do fluxo
     */
    KafkaConfigEnum(String description) {
        this.description = description;
    }

    /**
     * Retorna a descrição associada ao fluxo.
     * @return descrição legível
     */
    public String getDescription() {
        return description;
    }
}
