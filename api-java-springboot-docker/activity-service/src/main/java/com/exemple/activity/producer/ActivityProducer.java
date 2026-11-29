
package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.logging.CorrelationContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class ActivityProducer {

    private static final Logger log = LoggerFactory.getLogger(ActivityProducer.class);
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper mapper;
    private final Duration sendTimeout;

    public ActivityProducer(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper mapper,
            @Value("${app.kafka.producer.send-timeout:10s}") Duration sendTimeout) {
        this.kafkaTemplate = kafkaTemplate;
        this.mapper = mapper;
        this.sendTimeout = sendTimeout;
    }

    // Recebe o tópico por parâmetro dinamicamente
    public void publishActivity(KafkaConfigEnum config, String activityJson) {
        send(config, null, activityJson);
    }

    public void publishEvent(KafkaConfigEnum config, ActivityEvent event) {
        String jsonMessage;
        try {
            jsonMessage = mapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Falha ao serializar evento Kafka", e);
        }

        send(config, event.getId(), jsonMessage);
        log.atInfo().addKeyValue("eventType", event.getEventType())
                .addKeyValue("topic", config.getTopic()).log("Kafka event confirmed");
    }

    private void send(KafkaConfigEnum config, String key, String payload) {
        try {
            sendAndConfirm(kafkaTemplate.send(record(config, key, payload)), config);
        } catch (KafkaException | org.springframework.kafka.KafkaException e) {
            throw new DependencyUnavailableException("Falha ao publicar evento Kafka", e);
        }
    }

    private ProducerRecord<String, String> record(KafkaConfigEnum config, String key, String payload) {
        ProducerRecord<String, String> record = new ProducerRecord<>(config.getTopic(), key, payload);
        String correlationId = MDC.get(CorrelationContext.MDC_KEY);
        if (correlationId != null) {
            record.headers().add(CorrelationContext.HEADER,
                    CorrelationContext.validOrNew(correlationId).getBytes(StandardCharsets.US_ASCII));
        }
        return record;
    }

    private void sendAndConfirm(
            CompletableFuture<SendResult<String, String>> sendResult,
            KafkaConfigEnum config) {
        try {
            sendResult.get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DependencyUnavailableException("Publicação interrompida no tópico " + config.getTopic(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new DependencyUnavailableException("Não foi possível confirmar publicação no tópico "
                    + config.getTopic(), e);
        }
    }
}