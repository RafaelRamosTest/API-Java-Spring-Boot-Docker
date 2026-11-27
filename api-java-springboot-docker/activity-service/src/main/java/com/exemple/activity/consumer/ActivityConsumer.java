
package com.exemple.activity.consumer;

import com.exemple.activity.audit.AuditRoute;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.service.ActivityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor // 👈 O Lombok gera o construtor automaticamente para todos os campos 'final'
public class ActivityConsumer {

    private final ObjectMapper mapper;
    private final ActivityService activityService;
    private final ActivityMapper activityMapper; // 👈 Injeta o Mapper

    // Listener 1: Focado em escutar e salvar novos CADASTROS (POST)
    @KafkaListener(
            topics = "#{T(com.exemple.activity.enums.KafkaConfigEnum).ATIVIDADES.getTopic()}",
            groupId = "#{T(com.exemple.activity.enums.KafkaConfigEnum).ATIVIDADES.getGroupId()}"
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
                activityService.saveActivityKafka(activity, createDto);
                System.out.println("✅ [MongoDB] Atividade cadastrada com sucesso!");
            }
            case UPDATE -> {
                ActivityWritePayload updateDto = mapper.convertValue(
                        requirePayload(event),
                        ActivityWritePayload.class
                );
                activityService.updateActivityKafka(event, updateDto);
                System.out.println("✅ [MongoDB] Atividade atualizada com sucesso!");
            }
            default -> throw new IllegalArgumentException(
                    "Tipo de evento não suportado no tópico de atividades: " + event.getEventType()
            );
        }
    }

    // Listener 2: Focado em escutar e salvar LOGS DE CONSULTA (GET)
    @KafkaListener(
            topics = "#{T(com.exemple.activity.enums.KafkaConfigEnum).LOGS.getTopic()}",
            groupId = "#{T(com.exemple.activity.enums.KafkaConfigEnum).LOGS.getGroupId()}"
    )
    public void consumeLog(String message) {
        ActivityEvent event = readEvent(message);
        ActivityLog dto = mapper.convertValue(requirePayload(event), ActivityLog.class);
        ActivityLog log = activityMapper.toActivityLog(event, dto);
        log.setRoute(AuditRoute.normalize(log.getRoute()));
        if ("ERROR".equals(log.getStatus())) {
            log.setErrorMessage("Falha na operação");
        }
        activityService.saveLogKafka(log);
        System.out.println("✅ Log salvo no activity_log com sucesso.");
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