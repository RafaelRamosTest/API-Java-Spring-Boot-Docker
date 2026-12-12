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

/** Testa as configurações de tópicos, consumidores e tratamento de erros Kafka sem broker real. */
class KafkaSettingsTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory().setConversionService(
                    ApplicationConversionService.getSharedInstance()))
            .withUserConfiguration(KafkaSettings.class, KafkaTopicConfig.class, ListenerTestConfig.class);

    /** Verifica padrões compartilhados pelas configurações e pelos listeners. */
    @Test
    void defaultsAreSharedByTopicsAndListeners() {
        // Sobe um contexto isolado e compara os padrões com os grupos registrados nos listeners.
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

    /** Verifica que propriedades personalizadas chegam aos tópicos e contêineres dos listeners. */
    @Test
    void customValuesReachTopicsAndActualListenerContainers() {
        // Injeta propriedades personalizadas, incluindo tópicos, tentativas e timeouts.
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
            // Os beans de tópicos e contêineres devem refletir os mesmos valores.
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

    /** Verifica que propriedades Kafka inválidas impedem a inicialização do contexto. */
    @Test
    void invalidConfigurationFailsAtStartup() {
        // Cada propriedade inválida é aplicada isoladamente para verificar falha antecipada.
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

    /** Verifica o mapeamento de variáveis de ambiente para configurações e listeners. */
    @Test
    void springEnvironmentVariablesConfigureNames() {
        // SystemEnvironmentPropertySource reproduz a conversão de nomes de variáveis do Spring.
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

    /** Verifica com Mockito o envio à DLT configurada na partição original. */
    @Test
    void recovererPublishesToConfiguredTopicDltOnOriginalPartition() {
        // O envio simulado conclui imediatamente, permitindo capturar os registros de DLT.
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                4, 1, 0, 0, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        SendResult<String, String> result = mock(SendResult.class);
        when(template.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(result));
        DefaultErrorHandler handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings,
                mock(com.exemple.activity.service.OperationTrackingService.class), new ObjectMapper());
        for (KafkaConfigEnum topic : KafkaConfigEnum.values()) {
            ConsumerRecord<String, String> record = new ConsumerRecord<>(settings.topic(topic), 2, 0, "key", "value");
            assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isTrue();
        }
        // Confere o sufixo do tópico e a preservação da partição original.
        ArgumentCaptor<ProducerRecord<String, String>> records = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template, org.mockito.Mockito.times(2)).send(records.capture());
        assertThat(records.getAllValues()).extracting(ProducerRecord::topic)
                .containsExactly("custom-activities.DLT", "custom-logs.DLT");
        assertThat(records.getAllValues()).allSatisfy(record -> assertThat(record.partition()).isEqualTo(2));
    }

    /** Verifica que o recuperador respeita o número de tentativas antes de enviar à DLT. */
    @Test
    void recovererHonorsConfiguredRetryCount() {
        // Com duas tentativas configuradas, somente a terceira falha deve publicar na DLT.
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                1, 1, 0, 2, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        DefaultErrorHandler handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings,
                mock(com.exemple.activity.service.OperationTrackingService.class), new ObjectMapper());
        ConsumerRecord<String, String> record = new ConsumerRecord<>("custom-activities", 0, 0, "key", "value");
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isTrue();
        verify(template).send(any(ProducerRecord.class));
    }

    @Test
    void normallyFatalExceptionsAlsoExhaustConfiguredRetries() {
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                1, 1, 0, 1, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        var tracking = mock(com.exemple.activity.service.OperationTrackingService.class);
        var handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings, tracking, new ObjectMapper());
        var record = new ConsumerRecord<>("custom-activities", 0, 0, "key",
                "{\"eventType\":\"UPDATE\",\"id\":\"a\",\"userId\":\"u\",\"operationId\":\"op\"}");
        var failure = new org.springframework.messaging.converter.MessageConversionException("invalid");
        assertThat(handler.handleOne(failure, record, null, null)).isFalse();
        verify(template, org.mockito.Mockito.never()).send(any(ProducerRecord.class));
        assertThat(handler.handleOne(failure, record, null, null)).isTrue();
        verify(tracking).processingFailed(any());
    }

    @Test
    void dltMustBeConfirmedBeforeMarkingProcessingFailed() {
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                1, 1, 0, 0, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        var tracking = mock(com.exemple.activity.service.OperationTrackingService.class);
        var handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings, tracking, new ObjectMapper());
        var record = new ConsumerRecord<>("custom-activities", 0, 0, "key",
                "{\"eventType\":\"UPDATE\",\"id\":\"a\",\"userId\":\"u\",\"operationId\":\"op\"}");
        var failed = new CompletableFuture<SendResult<String, String>>();
        failed.completeExceptionally(new IllegalStateException("DLT unavailable"));
        when(template.send(any(ProducerRecord.class))).thenReturn(failed);
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        org.mockito.Mockito.verifyNoInteractions(tracking);

        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isTrue();
        var order = org.mockito.Mockito.inOrder(template, tracking);
        order.verify(template, org.mockito.Mockito.times(2)).send(any(ProducerRecord.class));
        order.verify(tracking).verify(any());
        order.verify(tracking).processingFailed(any());
    }

    @Test
    void processingFailureIsReportedOnlyAfterRetriesAndStatusWriteFailureIsNotAcknowledged() {
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                1, 1, 0, 1, Duration.ofSeconds(1), Duration.ofSeconds(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        var tracking = mock(com.exemple.activity.service.OperationTrackingService.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("mongo unavailable"))
                .when(tracking).processingFailed(any());
        var handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings, tracking, new ObjectMapper());
        var record = new ConsumerRecord<>("custom-activities", 0, 0, "key",
                "{\"eventType\":\"UPDATE\",\"id\":\"a\",\"userId\":\"u\",\"operationId\":\"op\"}");
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        org.mockito.Mockito.verifyNoInteractions(tracking);
        verify(template, org.mockito.Mockito.never()).send(any(ProducerRecord.class));
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        verify(template).send(any(ProducerRecord.class));
        verify(tracking).processingFailed(any());
    }

    @Test
    void dltSendTimeoutDoesNotMarkProcessingFailed() {
        KafkaSettings settings = new KafkaSettings("custom-activities", "custom-logs", "group-a", "group-b",
                1, 1, 0, 0, Duration.ofSeconds(1), Duration.ofMillis(1));
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        var pending = new CompletableFuture<SendResult<String, String>>() {
            @Override
            public SendResult<String, String> get(long timeout, java.util.concurrent.TimeUnit unit)
                    throws java.util.concurrent.TimeoutException {
                throw new java.util.concurrent.TimeoutException("confirmation unknown");
            }
        };
        when(template.send(any(ProducerRecord.class))).thenReturn(pending);
        var tracking = mock(com.exemple.activity.service.OperationTrackingService.class);
        var handler = new KafkaListenerConfig().kafkaErrorHandler(template, settings, tracking, new ObjectMapper());
        var record = new ConsumerRecord<>("custom-activities", 0, 0, "key",
                "{\"eventType\":\"UPDATE\",\"id\":\"a\",\"userId\":\"u\",\"operationId\":\"op\"}");
        assertThat(handler.handleOne(new IllegalStateException("failed"), record, null, null)).isFalse();
        pending.complete(mock(SendResult.class));
        org.mockito.Mockito.verifyNoInteractions(tracking);
    }

    /** Extrai o grupo configurado para cada tópico registrado nos listeners. */
    private static Map<String, String> listenerGroups(KafkaListenerEndpointRegistry registry) {
        // Transforma os contêineres registrados em um mapa tópico-grupo para comparação.
        return registry.getListenerContainers().stream()
                .collect(Collectors.toMap(container -> container.getContainerProperties().getTopics()[0],
                        container -> container.getContainerProperties().getGroupId()));
    }

    /** Fornece beans de teste para registrar listeners sem iniciar consumidores reais. */
    @Configuration(proxyBeanMethods = false)
    @EnableKafka
    static class ListenerTestConfig {
        /** Cria o consumidor com persistência e mapeador simulados. */
        @Bean
        ActivityConsumer activityConsumer() {
            return new ActivityConsumer(new ObjectMapper(), mock(ActivityKafkaPersistenceService.class),
                    mock(ActivityMapper.class), mock(com.exemple.activity.service.OperationTrackingService.class));
        }

        /** Cria a fábrica de listeners sem inicialização automática e com consumidor simulado. */
        @Bean
        ConcurrentKafkaListenerContainerFactory<Object, Object> kafkaListenerContainerFactory() {
            // Desliga o início automático para registrar listeners sem conectar a um broker.
            ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                    new ConcurrentKafkaListenerContainerFactory<>();
            factory.setConsumerFactory(mock(ConsumerFactory.class));
            factory.setAutoStartup(false);
            return factory;
        }
    }
}
