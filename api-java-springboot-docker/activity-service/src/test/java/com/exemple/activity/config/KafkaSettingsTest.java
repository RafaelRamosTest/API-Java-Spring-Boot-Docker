package com.exemple.activity.config;

import com.exemple.activity.consumer.ActivityConsumer;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.service.ActivityKafkaPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

class KafkaSettingsTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory().setConversionService(
                    ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(KafkaSettings.class, KafkaTopicConfig.class, ListenerTestConfig.class);

    @Test
    void defaultsAreSharedByTopicsAndListeners() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            KafkaSettings settings = context.getBean(KafkaSettings.class);
            assertThat(settings.topic(KafkaConfigEnum.ATIVIDADES)).isEqualTo("activities-topic");
            assertThat(settings.topic(KafkaConfigEnum.LOGS)).isEqualTo("activities-log-topic");
            assertThat(settings.group(KafkaConfigEnum.ATIVIDADES)).isEqualTo("activity-group");
            assertThat(settings.group(KafkaConfigEnum.LOGS)).isEqualTo("activity-group");
            assertThat(settings.partitions()).isEqualTo(1);
            assertThat(settings.replicas()).isEqualTo(1);
            assertThat(settings.retryInterval()).isEqualTo(1000);
            assertThat(settings.maxRetries()).isEqualTo(3);
            assertThat(settings.sendTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(settings.dltSendTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(listenerGroups(context.getBean(KafkaListenerEndpointRegistry.class)))
                    .containsEntry("activities-topic", "activity-group")
                    .containsEntry("activities-log-topic", "activity-group");
        });
    }

    @Test
    void customValuesReachTopicsAndActualListenerContainers() {
        contextRunner.withPropertyValues(
                "app.kafka.topics.activities=custom-activities",
                "app.kafka.topics.logs=custom-logs",
                "app.kafka.consumer.groups.activities=custom-activity-group",
                "app.kafka.consumer.groups.logs=custom-log-group",
                "app.kafka.topics.partitions=4",
                "app.kafka.topics.replicas=2",
                "app.kafka.consumer.retry.interval=25",
                "app.kafka.consumer.retry.max-attempts=0",
                "app.kafka.producer.send-timeout=2s",
                "app.kafka.consumer.dlt.send-timeout=3s").run(context -> {
            assertThat(context).hasNotFailed();
            KafkaSettings settings = context.getBean(KafkaSettings.class);
            assertThat(settings.retryInterval()).isEqualTo(25);
            assertThat(settings.maxRetries()).isZero();
            assertThat(settings.sendTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(settings.dltSendTimeout()).isEqualTo(Duration.ofSeconds(3));
            assertThat(context.getBeansOfType(NewTopic.class).values())
                    .extracting(NewTopic::name)
                    .containsExactlyInAnyOrder("custom-activities", "custom-logs",
                            "custom-activities.DLT", "custom-logs.DLT");
            assertThat(context.getBeansOfType(NewTopic.class).values()).allSatisfy(topic -> {
                assertThat(topic.numPartitions()).isEqualTo(4);
                assertThat(topic.replicationFactor()).isEqualTo((short) 2);
            });
            assertThat(listenerGroups(context.getBean(KafkaListenerEndpointRegistry.class)))
                    .containsOnlyKeys("custom-activities", "custom-logs")
                    .containsEntry("custom-activities", "custom-activity-group")
                    .containsEntry("custom-logs", "custom-log-group");
        });
    }

    @Test
    void invalidConfigurationFailsAtStartup() {
        String[] invalidProperties = {
                "app.kafka.topics.activities=",
                "app.kafka.topics.logs=not valid",
                "app.kafka.topics.logs=..",
                "app.kafka.topics.activities=" + "a".repeat(246),
                "app.kafka.topics.logs=activities-topic",
                "app.kafka.topics.logs=activities-topic.DLT",
                "app.kafka.consumer.groups.activities= ",
                "app.kafka.consumer.groups.logs=bad group",
                "app.kafka.consumer.groups.logs=" + "a".repeat(32768),
                "app.kafka.topics.partitions=0",
                "app.kafka.topics.partitions=-1",
                "app.kafka.topics.replicas=0",
                "app.kafka.topics.replicas=32768",
                "app.kafka.consumer.retry.interval=-1",
                "app.kafka.consumer.retry.max-attempts=-1",
                "app.kafka.consumer.retry.max-attempts=9223372036854775807",
                "app.kafka.producer.send-timeout=0ms",
                "app.kafka.producer.send-timeout=-1s",
                "app.kafka.producer.send-timeout=99999999999999999999s",
                "app.kafka.consumer.dlt.send-timeout=0ms",
                "app.kafka.consumer.dlt.send-timeout=-1s"
        };
        for (String property : invalidProperties) {
            contextRunner.withPropertyValues(property).run(context ->
                    assertThat(context).as(property).hasFailed());
        }
    }

    @Test
    void springEnvironmentVariablesConfigureNames() {
        contextRunner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                new SystemEnvironmentPropertySource("testEnv", Map.of(
                        "APP_KAFKA_TOPICS_ACTIVITIES", "env-activities",
                        "APP_KAFKA_TOPICS_LOGS", "env-logs",
                        "APP_KAFKA_CONSUMER_GROUPS_ACTIVITIES", "env-group-a",
                        "APP_KAFKA_CONSUMER_GROUPS_LOGS", "env-group-b",
                        "APP_KAFKA_TOPICS_PARTITIONS", "3",
                        "APP_KAFKA_TOPICS_REPLICAS", "2",
                        "APP_KAFKA_CONSUMER_RETRY_INTERVAL", "50",
                        "APP_KAFKA_CONSUMER_RETRY_MAX_ATTEMPTS", "0",
                        "APP_KAFKA_PRODUCER_SEND_TIMEOUT", "4s",
                        "APP_KAFKA_CONSUMER_DLT_SEND_TIMEOUT", "5s"))))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    KafkaSettings settings = context.getBean(KafkaSettings.class);
                    assertThat(settings.partitions()).isEqualTo(3);
                    assertThat(settings.replicas()).isEqualTo(2);
                    assertThat(settings.retryInterval()).isEqualTo(50);
                    assertThat(settings.maxRetries()).isZero();
                    assertThat(settings.sendTimeout()).isEqualTo(Duration.ofSeconds(4));
                    assertThat(settings.dltSendTimeout()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(listenerGroups(context.getBean(KafkaListenerEndpointRegistry.class)))
                            .containsEntry("env-activities", "env-group-a")
                            .containsEntry("env-logs", "env-group-b");
                });
    }

    @Test
    void recovererPublishesToConfiguredTopicDltOnOriginalPartition() {
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                4, 1, 0, 0, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        SendResult<String, String> result = mock(SendResult.class);
        when(template.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(result));
        DefaultErrorHandler handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings);
        for (KafkaConfigEnum topic : KafkaConfigEnum.values()) {
            ConsumerRecord<String, String> record = new ConsumerRecord<>(settings.topic(topic), 2, 0, "key", "value");
            assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isTrue();
        }
        ArgumentCaptor<ProducerRecord<String, String>> records = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template, org.mockito.Mockito.times(2)).send(records.capture());
        assertThat(records.getAllValues()).extracting(ProducerRecord::topic)
                .containsExactly("custom-activities.DLT", "custom-logs.DLT");
        assertThat(records.getAllValues()).allSatisfy(record -> assertThat(record.partition()).isEqualTo(2));
    }

    @Test
    void recovererHonorsConfiguredRetryCount() {
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                1, 1, 0, 2, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        DefaultErrorHandler handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings);
        ConsumerRecord<String, String> record = new ConsumerRecord<>("custom-activities", 0, 0, "key", "value");
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isTrue();
        verify(template).send(any(ProducerRecord.class));
    }

    private static Map<String, String> listenerGroups(KafkaListenerEndpointRegistry registry) {
        return registry.getListenerContainers().stream()
                .collect(Collectors.toMap(container -> container.getContainerProperties().getTopics()[0],
                        container -> container.getContainerProperties().getGroupId()));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableKafka
    static class ListenerTestConfig {
        @Bean
        ActivityConsumer activityConsumer() {
            return new ActivityConsumer(new ObjectMapper(), mock(ActivityKafkaPersistenceService.class),
                    mock(ActivityMapper.class));
        }

        @Bean
        ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory() {
            ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                    new ConcurrentKafkaListenerContainerFactory<>();
            factory.setConsumerFactory(mock(ConsumerFactory.class));
            factory.setAutoStartup(false);
            return factory;
        }
    }
}
