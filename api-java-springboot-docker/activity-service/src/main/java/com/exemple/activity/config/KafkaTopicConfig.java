package com.exemple.activity.config;

import com.exemple.activity.enums.KafkaConfigEnum;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    @Value("${app.kafka.topics.partitions:1}")
    private int partitions;

    @Value("${app.kafka.topics.replicas:1}")
    private int replicas;

    @Bean
    public NewTopic activitiesTopic() {
        return topic(KafkaConfigEnum.ATIVIDADES.getTopic());
    }

    @Bean
    public NewTopic activityLogsTopic() {
        return topic(KafkaConfigEnum.LOGS.getTopic());
    }

    @Bean
    public NewTopic activitiesDeadLetterTopic() {
        return topic(deadLetterTopic(KafkaConfigEnum.ATIVIDADES));
    }

    @Bean
    public NewTopic activityLogsDeadLetterTopic() {
        return topic(deadLetterTopic(KafkaConfigEnum.LOGS));
    }

    public static String deadLetterTopic(KafkaConfigEnum config) {
        return config.getTopic() + ".DLT";
    }

    private NewTopic topic(String name) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(replicas)
                .build();
    }
}
