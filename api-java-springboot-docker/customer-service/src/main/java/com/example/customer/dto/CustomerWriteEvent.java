package com.example.customer.dto;

import java.util.UUID;

public record CustomerWriteEvent(UUID operationId, String type, Long targetId, String payload) {
    public static String context(UUID id) {
        return "customer-event-v1:" + id;
    }
}
