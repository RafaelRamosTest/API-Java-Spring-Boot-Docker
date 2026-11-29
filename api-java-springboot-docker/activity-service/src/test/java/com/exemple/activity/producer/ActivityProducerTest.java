package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.logging.CorrelationContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ActivityProducerTest {

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void waitsForBrokerConfirmation() {
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), Duration.ofSeconds(1));
        ActivityEvent event = ActivityEvent.builder()
                .id("activity-1")
                .eventType(ActivityEvent.EventType.CREATE)
                .build();

        String correlationId = "e34662d3-52b0-4c0a-b534-52355426fa90";
        MDC.put(CorrelationContext.MDC_KEY, correlationId);
        try {
            producer.publishEvent(KafkaConfigEnum.ATIVIDADES, event);
        } finally {
            MDC.remove(CorrelationContext.MDC_KEY);
        }
        ArgumentCaptor<ProducerRecord<String, String>> record = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(record.capture());
        assertEquals("activities-topic", record.getValue().topic());
        assertEquals("activity-1", record.getValue().key());
        assertEquals(correlationId, new String(record.getValue().headers()
                .lastHeader(CorrelationContext.HEADER).value(), StandardCharsets.US_ASCII));
    }

    @Test
    void reportsBrokerSendFailure() {
        CompletableFuture<SendResult<String, String>> failedSend = new CompletableFuture<>();
        failedSend.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(failedSend);
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), Duration.ofSeconds(1));
        ActivityEvent event = ActivityEvent.builder()
                .id("activity-1")
                .eventType(ActivityEvent.EventType.CREATE)
                .build();

        assertThrows(DependencyUnavailableException.class, () -> producer.publishEvent(KafkaConfigEnum.ATIVIDADES, event));
    }

    @Test
    void reportsSynchronousBrokerFailure() {
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenThrow(new org.apache.kafka.common.KafkaException("broker unavailable"));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), Duration.ofSeconds(1));
        assertThrows(DependencyUnavailableException.class,
                () -> producer.publishActivity(KafkaConfigEnum.LOGS, "{}"));
    }

    @Test
    void propagatesCorrelationForSerializedAuditEvents() {
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), Duration.ofSeconds(1));
        String correlationId = "e34662d3-52b0-4c0a-b534-52355426fa90";
        MDC.put(CorrelationContext.MDC_KEY, correlationId);
        try {
            producer.publishActivity(KafkaConfigEnum.LOGS, "{}");
        } finally {
            MDC.remove(CorrelationContext.MDC_KEY);
        }
        ArgumentCaptor<ProducerRecord<String, String>> record = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(record.capture());
        assertEquals(correlationId, new String(record.getValue().headers()
                .lastHeader(CorrelationContext.HEADER).value(), StandardCharsets.US_ASCII));
    }
}
