package com.exemple.activity.config;

import com.exemple.activity.enums.KafkaConfigEnum;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    private final KafkaSettings settings;

    public KafkaTopicConfig(KafkaSettings settings) {
        this.settings = settings;
    }

    @Bean
    public NewTopic activitiesTopic() {
        return topic(settings.topic(KafkaConfigEnum.ATIVIDADES));
    }

    @Bean
    public NewTopic activityLogsTopic() {
        return topic(settings.topic(KafkaConfigEnum.LOGS));
    }

    @Bean
    public NewTopic activitiesDeadLetterTopic() {
        return topic(KafkaSettings.deadLetterTopic(settings.topic(KafkaConfigEnum.ATIVIDADES)));
    }

    @Bean
    public NewTopic activityLogsDeadLetterTopic() {
        return topic(KafkaSettings.deadLetterTopic(settings.topic(KafkaConfigEnum.LOGS)));
    }

    private NewTopic topic(String name) {
        return TopicBuilder.name(name)
                .partitions(settings.partitions())
                .replicas(settings.replicas())
                .build();
    }
}
