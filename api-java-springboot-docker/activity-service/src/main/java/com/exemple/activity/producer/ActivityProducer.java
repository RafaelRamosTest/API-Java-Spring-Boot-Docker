
package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.config.KafkaSettings;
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

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Serializa e publica mensagens Kafka, aguardando a confirmação dentro do prazo configurado. */
@Service
public class ActivityProducer {

    private static final Logger log = LoggerFactory.getLogger(ActivityProducer.class);
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper mapper;
    private final KafkaSettings settings;

    /** Recebe o KafkaTemplate, o serializador JSON e as configurações de publicação. */
    public ActivityProducer(
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper mapper,
            KafkaSettings settings) {
        this.kafkaTemplate = kafkaTemplate;
        this.mapper = mapper;
        this.settings = settings;
    }

    // Recebe o tópico por parâmetro dinamicamente
    /** Publica um JSON já serializado no tópico correspondente à configuração. */
    public void publishActivity(KafkaConfigEnum config, String activityJson) {
        send(config, null, activityJson);
    }

    /** Serializa um evento e o publica usando seu ID como chave Kafka. */
    public void publishEvent(KafkaConfigEnum config, ActivityEvent event) {
        // Serializa antes de enviar; falhas de conversão não devem gerar uma mensagem parcial.
        String jsonMessage;
        try {
            jsonMessage = mapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Falha ao serializar evento Kafka", e);
        }

        // Usa o ID como chave Kafka e só registra confirmação depois que o envio termina.
        send(config, event.getId(), jsonMessage);
        log.atInfo().addKeyValue("eventType", event.getEventType())
                .addKeyValue("topic", settings.topic(config)).log("Kafka event confirmed");
    }

    /** Envia o registro e traduz falhas de publicação para erro de dependência. */
    private void send(KafkaConfigEnum config, String key, String payload) {
        try {
            // O futuro do Kafka é aguardado para que a falha seja comunicada ao chamador.
            sendAndConfirm(kafkaTemplate.send(record(config, key, payload)), config);
        } catch (KafkaException | org.springframework.kafka.KafkaException e) {
            throw new DependencyUnavailableException("Falha ao publicar evento Kafka", e);
        }
    }

    /** Monta o registro Kafka e propaga o identificador de correlação quando presente no MDC. */
    private ProducerRecord<String, String> record(KafkaConfigEnum config, String key, String payload) {
        ProducerRecord<String, String> record = new ProducerRecord<>(settings.topic(config), key, payload);
        // Propaga o identificador do contexto de logs no cabeçalho, quando existir.
        String correlationId = MDC.get(CorrelationContext.MDC_KEY);
        if (correlationId != null) {
            record.headers().add(CorrelationContext.HEADER,
                    CorrelationContext.validOrNew(correlationId).getBytes(StandardCharsets.US_ASCII));
        }
        return record;
    }

    /** Aguarda a confirmação do envio e trata interrupções, falhas e expiração do prazo. */
    private void sendAndConfirm(
            CompletableFuture<SendResult<String, String>> sendResult,
            KafkaConfigEnum config) {
        try {
            // Limita a espera pela confirmação do broker ao prazo configurado.
            sendResult.get(settings.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            // Restaura a interrupção para que outras camadas possam observá-la.
            Thread.currentThread().interrupt();
            throw new DependencyUnavailableException("Publicação interrompida no tópico " + settings.topic(config), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new DependencyUnavailableException("Não foi possível confirmar publicação no tópico "
                    + settings.topic(config), e);
        }
    }
}