package com.exemple.activity.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Envelope de evento com operação, atividade, usuário e payload.
 * Lombok gera acessores, métodos utilitários, construtores e builder.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ActivityEvent {

    /** Tipos de operação que podem ser representados no evento. */
    public enum EventType {
        CREATE,
        UPDATE,
        DELETE,
        READ
    }

    private EventType eventType; // CREATE, UPDATE, DELETE, READ
    private String id;          // Útil para rastreio direto e fundamental no DELETE
    private String operationId;
    private String userId;      // Quem realizou a ação
    private Object payload;     // Dados associados ao evento
}
