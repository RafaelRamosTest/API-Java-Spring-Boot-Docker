package com.exemple.activity.config;

import com.exemple.activity.enums.KafkaConfigEnum;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.time.Duration;

@Configuration
public class KafkaListenerConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${app.kafka.consumer.retry.interval:1000}") long retryInterval,
            @Value("${app.kafka.consumer.retry.max-attempts:3}") long maxRetries,
            @Value("${app.kafka.consumer.dlt.send-timeout:10s}") Duration dltSendTimeout) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) -> new org.apache.kafka.common.TopicPartition(
                        record.topic() + ".DLT",
                        record.partition()
                )
        );
        recoverer.setFailIfSendResultIsError(true);
        recoverer.setWaitForSendResultTimeout(dltSendTimeout);

        return new DefaultErrorHandler(recoverer, new FixedBackOff(retryInterval, maxRetries));
    }
}
