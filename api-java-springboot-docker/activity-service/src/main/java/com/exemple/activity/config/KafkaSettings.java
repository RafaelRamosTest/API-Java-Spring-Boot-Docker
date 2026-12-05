package com.exemple.activity.config;

import com.exemple.activity.enums.KafkaConfigEnum;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

@Component
public class KafkaSettings {
    private final String activitiesTopic;
    private final String logsTopic;
    private final String activitiesGroup;
    private final String logsGroup;
    private final int partitions;
    private final int replicas;
    private final long retryInterval;
    private final long maxRetries;
    private final Duration sendTimeout;
    private final Duration dltSendTimeout;

    public KafkaSettings(
            @Value("${app.kafka.topics.activities:activities-topic}") String activitiesTopic,
            @Value("${app.kafka.topics.logs:activities-log-topic}") String logsTopic,
            @Value("${app.kafka.consumer.groups.activities:activity-group}") String activitiesGroup,
            @Value("${app.kafka.consumer.groups.logs:activity-group}") String logsGroup,
            @Value("${app.kafka.topics.partitions:1}") int partitions,
            @Value("${app.kafka.topics.replicas:1}") int replicas,
            @Value("${app.kafka.consumer.retry.interval:1000}") long retryInterval,
            @Value("${app.kafka.consumer.retry.max-attempts:3}") long maxRetries,
            @Value("${app.kafka.producer.send-timeout:10s}") Duration sendTimeout,
            @Value("${app.kafka.consumer.dlt.send-timeout:10s}") Duration dltSendTimeout) {
        validateTopic("app.kafka.topics.activities", activitiesTopic);
        validateTopic("app.kafka.topics.logs", logsTopic);
        validateTopic("activities DLT", deadLetterTopic(activitiesTopic));
        validateTopic("logs DLT", deadLetterTopic(logsTopic));
        Set<String> names = new HashSet<>(Set.of(activitiesTopic, deadLetterTopic(activitiesTopic)));
        if (!names.add(logsTopic) || !names.add(deadLetterTopic(logsTopic))) {
            throw new IllegalArgumentException("Kafka topics and DLT topics must be distinct");
        }
        validateGroup("app.kafka.consumer.groups.activities", activitiesGroup);
        validateGroup("app.kafka.consumer.groups.logs", logsGroup);
        if (partitions < 1) {
            throw new IllegalArgumentException("app.kafka.topics.partitions must be positive");
        }
        if (replicas < 1 || replicas > Short.MAX_VALUE) {
            throw new IllegalArgumentException("app.kafka.topics.replicas must be between 1 and 32767");
        }
        if (retryInterval < 0 || maxRetries < 0 || maxRetries == Long.MAX_VALUE) {
            throw new IllegalArgumentException("Kafka retry interval and max-attempts must be non-negative and finite");
        }
        validateTimeout("app.kafka.producer.send-timeout", sendTimeout);
        validateTimeout("app.kafka.consumer.dlt.send-timeout", dltSendTimeout);
        this.activitiesTopic = activitiesTopic;
        this.logsTopic = logsTopic;
        this.activitiesGroup = activitiesGroup;
        this.logsGroup = logsGroup;
        this.partitions = partitions;
        this.replicas = replicas;
        this.retryInterval = retryInterval;
        this.maxRetries = maxRetries;
        this.sendTimeout = sendTimeout;
        this.dltSendTimeout = dltSendTimeout;
    }

    public String topic(KafkaConfigEnum config) {
        return switch (config) {
            case ATIVIDADES -> activitiesTopic;
            case LOGS -> logsTopic;
        };
    }

    public String group(KafkaConfigEnum config) {
        return switch (config) {
            case ATIVIDADES -> activitiesGroup;
            case LOGS -> logsGroup;
        };
    }

    public static String deadLetterTopic(String topic) {
        return topic + ".DLT";
    }

    public int partitions() { return partitions; }
    public int replicas() { return replicas; }
    public long retryInterval() { return retryInterval; }
    public long maxRetries() { return maxRetries; }
    public Duration sendTimeout() { return sendTimeout; }
    public Duration dltSendTimeout() { return dltSendTimeout; }

    private static void validateTopic(String property, String topic) {
        if (topic == null || topic.isEmpty() || topic.length() > 249
                || topic.equals(".") || topic.equals("..") || !topic.matches("[a-zA-Z0-9._-]+")) {
            throw new IllegalArgumentException(property + " is not a valid Kafka topic name");
        }
    }

    private static void validateGroup(String property, String group) {
        if (group == null || group.isBlank() || group.getBytes(StandardCharsets.UTF_8).length > Short.MAX_VALUE
                || group.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException(property
                    + " must be non-blank, at most 32767 UTF-8 bytes and contain no whitespace or control characters");
        }
    }

    private static void validateTimeout(String property, Duration timeout) {
        try {
            if (timeout == null || timeout.isNegative() || timeout.toMillis() < 1) {
                throw new IllegalArgumentException(property + " must be at least 1ms");
            }
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(property + " exceeds the supported millisecond range", e);
        }
    }
}
