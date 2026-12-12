package com.exemple.activity.config;

import com.exemple.activity.logging.KafkaCorrelationInterceptor;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.service.OperationTrackingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/** Configura os listeners Kafka, a correlação dos registros e a recuperação de falhas. */
@Configuration
public class KafkaListenerConfig {
    private static final Logger log = LoggerFactory.getLogger(KafkaListenerConfig.class);

    /** Cria a fábrica de listeners usando as propriedades do Spring e o interceptor de correlação. */
    @Bean
    public ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumerFactory) {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
        // Reaproveita a configuração automática do Spring Boot antes de adicionar a correlação.
        configurer.configure(factory, consumerFactory);
        factory.setRecordInterceptor(new KafkaCorrelationInterceptor());
        return factory;
    }

    /** Configura novas tentativas e o envio para a DLT na mesma partição após falhas. */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(
            KafkaTemplate<String, String> kafkaTemplate,
            KafkaSettings settings, OperationTrackingService tracking, ObjectMapper mapper) {
        // Após esgotar as tentativas, encaminha o registro à DLT na partição de origem.
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) -> new org.apache.kafka.common.TopicPartition(
                        KafkaSettings.deadLetterTopic(record.topic()),
                        record.partition()
                )
        );
        // Aguarda o resultado do envio e trata uma falha de publicação como falha de recuperação.
        recoverer.setFailIfSendResultIsError(true);
        recoverer.setWaitForSendResultTimeout(settings.dltSendTimeout());

        // FixedBackOff recebe o intervalo e o número de novas tentativas configurados.
        DefaultErrorHandler handler = new DefaultErrorHandler((record, exception) -> {
            recoverer.accept(record, exception);
            if (!settings.topic(KafkaConfigEnum.ATIVIDADES).equals(record.topic())
                    || !(record.value() instanceof String value)) return;
            ActivityEvent event;
            try {
                event = mapper.readValue(value, ActivityEvent.class);
            } catch (java.io.IOException e) {
                log.warn("DLT record has no readable operation envelope");
                return;
            }
            if (event == null || event.getOperationId() == null || event.getUserId() == null
                    || event.getId() == null || event.getEventType() == null
                    || event.getOperationId().isBlank() || event.getUserId().isBlank()
                    || event.getId().isBlank()) return;
            try {
                tracking.verify(event);
            } catch (ResourceNotFoundException | IllegalArgumentException e) {
                log.warn("DLT event does not match an operation");
                return;
            }
            tracking.processingFailed(event);
            log.atWarn().addKeyValue("operationId", event.getOperationId())
                    .log("Processing retries exhausted and dead-letter publication confirmed; status transition checked");
        }, new FixedBackOff(settings.retryInterval(), settings.maxRetries()));
        // Inclui exceções que o Spring normalmente classifica como fatais nas tentativas configuradas.
        handler.setClassifications(java.util.Collections.emptyMap(), true);
        return handler;
    }
}
