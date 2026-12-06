package com.exemple.activity.config;

import com.exemple.activity.enums.KafkaConfigEnum;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Declara os tópicos de atividades, logs e suas respectivas filas de mensagens não recuperadas. */
@Configuration
public class KafkaTopicConfig {

    private final KafkaSettings settings;

    /** Recebe as configurações usadas para declarar os tópicos. */
    public KafkaTopicConfig(KafkaSettings settings) {
        this.settings = settings;
    }

    /** Declara o tópico de eventos de atividades como bean do Spring. */
    @Bean
    public NewTopic activitiesTopic() {
        return topic(settings.topic(KafkaConfigEnum.ATIVIDADES));
    }

    /** Declara o tópico de eventos de log como bean do Spring. */
    @Bean
    public NewTopic activityLogsTopic() {
        return topic(settings.topic(KafkaConfigEnum.LOGS));
    }

    /** Declara a DLT associada ao tópico de atividades. */
    @Bean
    public NewTopic activitiesDeadLetterTopic() {
        return topic(KafkaSettings.deadLetterTopic(settings.topic(KafkaConfigEnum.ATIVIDADES)));
    }

    /** Declara a DLT associada ao tópico de logs. */
    @Bean
    public NewTopic activityLogsDeadLetterTopic() {
        return topic(KafkaSettings.deadLetterTopic(settings.topic(KafkaConfigEnum.LOGS)));
    }

    /** Constrói a declaração de um tópico com partições e réplicas configuradas. */
    private NewTopic topic(String name) {
        return TopicBuilder.name(name)
                .partitions(settings.partitions())
                .replicas(settings.replicas())
                .build();
    }
}
