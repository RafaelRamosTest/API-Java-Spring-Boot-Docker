
package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class ActivityProducer {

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
        sendAndConfirm(kafkaTemplate.send(config.getTopic(), activityJson), config);
    }

    public void publishEvent(KafkaConfigEnum config, ActivityEvent event) {
        String jsonMessage;
        try {
            jsonMessage = mapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Falha ao serializar evento Kafka", e);
        }

        var sendResult = event.getId() != null
                ? kafkaTemplate.send(config.getTopic(), event.getId(), jsonMessage)
                : kafkaTemplate.send(config.getTopic(), jsonMessage);
        sendAndConfirm(sendResult, config);
        System.out.println("✅ Evento [" + event.getEventType() + "] confirmado pelo Kafka no tópico ["
                + config.getTopic() + "] | ID: " + event.getId());
    }

    private void sendAndConfirm(
            CompletableFuture<SendResult<String, String>> sendResult,
            KafkaConfigEnum config) {
        try {
            sendResult.get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Publicação interrompida no tópico " + config.getTopic(), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Não foi possível confirmar publicação no tópico "
                    + config.getTopic(), e);
        }
    }
}