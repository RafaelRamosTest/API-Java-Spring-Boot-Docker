package com.example.customer.consumer;

import com.example.customer.service.CustomerOperations;
import com.example.customer.crypto.CustomerCipher;
import com.example.customer.dto.CustomerWriteEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/** Recebe eventos Kafka para executar operações de clientes registradas anteriormente. */
@Component
class CustomerEventConsumer {
    private static final Logger log = LoggerFactory.getLogger(CustomerEventConsumer.class);
    private final CustomerOperations operations;
    private final CustomerCipher cipher;
    private final ObjectMapper json;

    /** Recebe os componentes de processamento, decifragem e leitura dos eventos. */
    CustomerEventConsumer(CustomerOperations operations, CustomerCipher cipher, ObjectMapper json) {
        this.operations = operations;
        this.cipher = cipher;
        this.json = json;
    }

    /** Valida chave e conteúdo do evento antes de processá-lo, sem registrar dados pessoais nos erros. */
    @KafkaListener(topics = "${app.customer.kafka.topic}")
    void consume(String message, @Header(name = KafkaHeaders.RECEIVED_KEY, required = false) String key) {
        UUID id;
        CustomerWriteEvent event;
        try {
            if (key == null) {
                throw new IllegalArgumentException("Missing event key");
            }
            id = UUID.fromString(key);
            event = json.readValue(cipher.decrypt(message, CustomerWriteEvent.context(id)), CustomerWriteEvent.class);
            if (event == null || !id.equals(event.operationId()) || event.payload() == null) {
                throw new IllegalArgumentException("Invalid event");
            }
        } catch (IllegalArgumentException | IllegalStateException | JsonProcessingException ex) {
            log.warn("Discarding invalid customer event");
            return;
        }
        try {
            operations.process(event);
        } catch (RuntimeException ex) {
            // Database exception messages can contain personal data.
            log.error("Customer event processing failed; operation remains pending");
            throw new IllegalStateException("Customer event processing failed");
        }
    }
}
