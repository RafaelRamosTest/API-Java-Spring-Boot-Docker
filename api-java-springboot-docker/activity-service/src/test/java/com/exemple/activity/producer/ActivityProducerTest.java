package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.config.KafkaSettings;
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

/** Testa a publicação Kafka com template simulado pelo Mockito, sem broker real. */
@ExtendWith(MockitoExtension.class)
class ActivityProducerTest {

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    /** Verifica o envio confirmado com tópico, chave e ID de correlação esperados. */
    @Test
    void waitsForBrokerConfirmation() {
        // Um future concluído simula a confirmação do broker sem conexão Kafka.
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), settings());
        ActivityEvent event = ActivityEvent.builder()
                .id("activity-1")
                .eventType(ActivityEvent.EventType.CREATE)
                .build();

        // Insere a correlação no MDC e a remove mesmo se a publicação falhar.
        String correlationId = "e34662d3-52b0-4c0a-b534-52355426fa90";
        MDC.put(CorrelationContext.MDC_KEY, correlationId);
        try {
            producer.publishEvent(KafkaConfigEnum.ATIVIDADES, event);
        } finally {
            MDC.remove(CorrelationContext.MDC_KEY);
        }
        // Captura o registro enviado para conferir tópico, chave e cabeçalho.
        ArgumentCaptor<ProducerRecord<String, String>> record = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(record.capture());
        assertEquals("activities-topic", record.getValue().topic());
        assertEquals("activity-1", record.getValue().key());
        assertEquals(correlationId, new String(record.getValue().headers()
                .lastHeader(CorrelationContext.HEADER).value(), StandardCharsets.US_ASCII));
    }

    /** Verifica que falha assíncrona de envio é convertida em erro de dependência. */
    @Test
    void reportsBrokerSendFailure() {
        // Um future concluído excepcionalmente reproduz falha assíncrona de envio.
        CompletableFuture<SendResult<String, String>> failedSend = new CompletableFuture<>();
        failedSend.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(failedSend);
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), settings());
        ActivityEvent event = ActivityEvent.builder()
                .id("activity-1")
                .eventType(ActivityEvent.EventType.CREATE)
                .build();

        assertThrows(DependencyUnavailableException.class, () -> producer.publishEvent(KafkaConfigEnum.ATIVIDADES, event));
    }

    /** Verifica que falha síncrona do Kafka é convertida em erro de dependência. */
    @Test
    void reportsSynchronousBrokerFailure() {
        // O template lança antes de devolver um future; o produtor deve traduzir a falha.
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenThrow(new org.apache.kafka.common.KafkaException("broker unavailable"));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), settings());
        assertThrows(DependencyUnavailableException.class,
                () -> producer.publishActivity(KafkaConfigEnum.LOGS, "{}"));
    }

    /** Verifica erro de dependência quando a confirmação excede o prazo configurado. */
    @Test
    void reportsConfirmationTimeout() {
        // Um future nunca concluído excede o timeout curto configurado no teste.
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(new CompletableFuture<>());
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(),
                new KafkaSettings("activities-topic", "activities-log-topic", "activity-group", "activity-group",
                        1, 1, 1000, 3, Duration.ofMillis(1), Duration.ofSeconds(1)));
        assertThrows(DependencyUnavailableException.class,
                () -> producer.publishActivity(KafkaConfigEnum.LOGS, "{}"));
    }

    /** Verifica a propagação da correlação em eventos de auditoria já serializados. */
    @Test
    void propagatesCorrelationForSerializedAuditEvents() {
        // Publica um JSON já serializado com correlação no MDC e captura seu cabeçalho.
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(), settings());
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

    /** Verifica o envio de atividades e logs aos respectivos tópicos configurados. */
    @Test
    void sendsToConfiguredActivityAndLogTopics() {
        // Configura nomes próprios e captura os dois registros para comparar seus destinos.
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        ActivityProducer producer = new ActivityProducer(kafkaTemplate, new ObjectMapper(),
                new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                        1, 1, 1000, 3, Duration.ofSeconds(1), Duration.ofSeconds(1)));
        producer.publishActivity(KafkaConfigEnum.ATIVIDADES, "{}");
        producer.publishActivity(KafkaConfigEnum.LOGS, "{}");
        ArgumentCaptor<ProducerRecord<String, String>> records = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate, org.mockito.Mockito.times(2)).send(records.capture());
        assertEquals("custom-activities", records.getAllValues().get(0).topic());
        assertEquals("custom-logs", records.getAllValues().get(1).topic());
    }

    /** Fornece configurações Kafka compartilhadas pelos testes. */
    private KafkaSettings settings() {
        return new KafkaSettings("activities-topic", "activities-log-topic", "activity-group", "activity-group",
                1, 1, 1000, 3, Duration.ofSeconds(1), Duration.ofSeconds(1));
    }
}
