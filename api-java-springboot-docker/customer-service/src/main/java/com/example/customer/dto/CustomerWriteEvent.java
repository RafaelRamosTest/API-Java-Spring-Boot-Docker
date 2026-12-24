package com.example.customer.dto;

import java.util.UUID;

/** Representa o evento de escrita associado a uma operação registrada no banco. */
public record CustomerWriteEvent(UUID operationId, String type, Long targetId, String payload) {
    /** Cria o contexto usado para associar a cifra do evento ao ID da operação. */
    public static String context(UUID id) {
        return "customer-event-v1:" + id;
    }
}
