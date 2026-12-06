package com.exemple.activity.config;

import com.exemple.activity.logging.KafkaCorrelationInterceptor;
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
            KafkaSettings settings) {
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
        return new DefaultErrorHandler(recoverer, new FixedBackOff(settings.retryInterval(), settings.maxRetries()));
    }
}
