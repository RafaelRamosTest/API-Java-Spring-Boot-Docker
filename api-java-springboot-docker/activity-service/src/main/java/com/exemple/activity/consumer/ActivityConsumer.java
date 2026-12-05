
package com.exemple.activity.consumer;

import com.exemple.activity.audit.AuditRoute;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.service.ActivityKafkaPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor // 👈 O Lombok gera o construtor automaticamente para todos os campos 'final'
public class ActivityConsumer {

    private static final Logger logger = LoggerFactory.getLogger(ActivityConsumer.class);
    private final ObjectMapper mapper;
    private final ActivityKafkaPersistenceService activityKafkaPersistenceService;
    private final ActivityMapper activityMapper; // 👈 Injeta o Mapper

    // Listener 1: Focado em escutar e salvar novos CADASTROS (POST)
    @KafkaListener(
            topics = "#{@kafkaSettings.topic(T(com.exemple.activity.enums.KafkaConfigEnum).ATIVIDADES)}",
            groupId = "#{@kafkaSettings.group(T(com.exemple.activity.enums.KafkaConfigEnum).ATIVIDADES)}"
    )
    public void consumeActivities(String message) {
        ActivityEvent event = readEvent(message);

        switch (event.getEventType()) {
            case CREATE -> {
                ActivityWritePayload createDto = mapper.convertValue(
                        requirePayload(event),
                        ActivityWritePayload.class
                );
                Activity activity = activityMapper.activityEntity(event, createDto);
                activity.setId(requireId(event));
                activityKafkaPersistenceService.saveActivityKafka(activity, createDto);
                logger.atInfo().addKeyValue("operation", "create").log("Activity event processed");
            }
            case UPDATE -> {
                ActivityWritePayload updateDto = mapper.convertValue(
                        requirePayload(event),
                        ActivityWritePayload.class
                );
                activityKafkaPersistenceService.updateActivityKafka(event, updateDto);
                logger.atInfo().addKeyValue("operation", "update").log("Activity event processed");
            }
            default -> throw new IllegalArgumentException(
                    "Tipo de evento não suportado no tópico de atividades: " + event.getEventType()
            );
        }
    }

    // Listener 2: Focado em escutar e salvar LOGS DE CONSULTA (GET)
    @KafkaListener(
            topics = "#{@kafkaSettings.topic(T(com.exemple.activity.enums.KafkaConfigEnum).LOGS)}",
            groupId = "#{@kafkaSettings.group(T(com.exemple.activity.enums.KafkaConfigEnum).LOGS)}"
    )
    public void consumeLog(String message) {
        ActivityEvent event = readEvent(message);
        ActivityLog dto = mapper.convertValue(requirePayload(event), ActivityLog.class);
        ActivityLog log = activityMapper.toActivityLog(event, dto);
        log.setRoute(AuditRoute.normalize(log.getRoute()));
        if ("ERROR".equals(log.getStatus())) {
            log.setErrorMessage("Falha na operação");
        }
        activityKafkaPersistenceService.saveLogKafka(log);
        logger.atInfo().addKeyValue("operation", "audit").log("Audit event processed");
    }

    private ActivityEvent readEvent(String message) {
        try {
            ActivityEvent event = mapper.readValue(message, ActivityEvent.class);
            if (event == null || event.getEventType() == null) {
                throw new IllegalArgumentException("Mensagem Kafka sem evento ou tipo de evento");
            }
            return event;
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Mensagem Kafka contém JSON inválido", e);
        }
    }

    private Object requirePayload(ActivityEvent event) {
        if (event.getPayload() == null) {
            throw new IllegalArgumentException("Evento Kafka sem payload");
        }
        return event.getPayload();
    }

    private String requireId(ActivityEvent event) {
        if (event.getId() == null || event.getId().isBlank()) {
            throw new IllegalArgumentException("Evento de atividade sem ID");
        }
        return event.getId();
    }
}