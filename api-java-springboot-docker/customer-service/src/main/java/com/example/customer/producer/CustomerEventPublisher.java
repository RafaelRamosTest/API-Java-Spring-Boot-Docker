package com.example.customer.producer;

import com.example.customer.crypto.CustomerCipher;
import com.example.customer.dto.CustomerWriteEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Publica no Kafka operações pendentes registradas na outbox do PostgreSQL. */
@Component
class CustomerEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(CustomerEventPublisher.class);
    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final CustomerCipher cipher;
    private final ObjectMapper json;

    /** Recebe banco, produtor, tópico e componentes necessários para proteger o evento. */
    CustomerEventPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka,
                           @Value("${app.customer.kafka.topic}") String topic,
                           CustomerCipher cipher, ObjectMapper json) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.topic = topic;
        this.cipher = cipher;
        this.json = json;
    }

    /** Envia lotes de pendências e permite nova tentativa quando a publicação não é confirmada. */
    @Scheduled(fixedDelayString = "${CUSTOMER_DISPATCH_INTERVAL_MS:5000}")
    void dispatch() {
        try {
            var events = jdbc.query("UPDATE customer_operations SET last_published_at=now() WHERE id IN "
                            + "(SELECT id FROM customer_operations WHERE status='PENDING' AND "
                            + "(last_published_at IS NULL OR last_published_at < now() - interval '30 seconds') "
                            + "ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 100) "
                            + "RETURNING id, operation_type, target_id, payload",
                    (rs, n) -> new CustomerWriteEvent(rs.getObject(1, UUID.class),
                            rs.getString(2), rs.getObject(3, Long.class), rs.getString(4)));
            for (CustomerWriteEvent event : events) {
                String encrypted = cipher.encrypt(json.writeValueAsString(event),
                        CustomerWriteEvent.context(event.operationId()));
                kafka.send(topic, event.operationId().toString(), encrypted).whenComplete((result, error) -> {
                    if (error != null) {
                        log.warn("Customer event publication not confirmed; it will be retried");
                    }
                });
            }
        } catch (DataAccessException | org.springframework.kafka.KafkaException | JsonProcessingException ex) {
            log.warn("Customer event dispatch unavailable; it will be retried");
        }
    }
}
