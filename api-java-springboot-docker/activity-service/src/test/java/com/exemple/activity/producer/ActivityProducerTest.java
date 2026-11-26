package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ActivityProducerTest {

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void waitsForBrokerConfirmation() {
        when(kafkaTemplate.send(eq("activities-topic"), eq("activity-1"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), Duration.ofSeconds(1));
        ActivityEvent event = ActivityEvent.builder()
                .id("activity-1")
                .eventType(ActivityEvent.EventType.CREATE)
                .build();

        producer.publishEvent(KafkaConfigEnum.ATIVIDADES, event);

        verify(kafkaTemplate).send(eq("activities-topic"), eq("activity-1"), anyString());
    }

    @Test
    void reportsBrokerSendFailure() {
        CompletableFuture<SendResult<String, String>> failedSend = new CompletableFuture<>();
        failedSend.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafkaTemplate.send(eq("activities-topic"), eq("activity-1"), anyString()))
                .thenReturn(failedSend);
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), Duration.ofSeconds(1));
        ActivityEvent event = ActivityEvent.builder()
                .id("activity-1")
                .eventType(ActivityEvent.EventType.CREATE)
                .build();

        assertThrows(IllegalStateException.class, () -> producer.publishEvent(KafkaConfigEnum.ATIVIDADES, event));
    }
}
