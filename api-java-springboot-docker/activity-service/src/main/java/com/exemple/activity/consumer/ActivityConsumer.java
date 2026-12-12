
package com.exemple.activity.consumer;

import com.exemple.activity.audit.AuditRoute;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.service.ActivityKafkaPersistenceService;
import com.exemple.activity.service.OperationTrackingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;

/** Consome eventos Kafka de atividades e auditoria e os encaminha para persistência. */
@Service
@RequiredArgsConstructor // 👈 O Lombok gera o construtor automaticamente para todos os campos 'final'
public class ActivityConsumer {

    private static final Logger logger = LoggerFactory.getLogger(ActivityConsumer.class);
    private final ObjectMapper mapper;
    private final ActivityKafkaPersistenceService activityKafkaPersistenceService;
    private final ActivityMapper activityMapper; // 👈 Injeta o Mapper
    private final OperationTrackingService operationTrackingService;

    /** Consome criações e atualizações do tópico de atividades configurado no Spring Kafka. */
    @KafkaListener(
            topics = "#{@kafkaSettings.topic(T(com.exemple.activity.enums.KafkaConfigEnum).ATIVIDADES)}",
            groupId = "#{@kafkaSettings.group(T(com.exemple.activity.enums.KafkaConfigEnum).ATIVIDADES)}"
    )
    public void consumeActivities(String message) {
        // Valida o envelope antes de escolher como converter e persistir o payload.
        ActivityEvent event = readEvent(message);

        operationTrackingService.verify(event);
        try {
            switch (event.getEventType()) {
                case CREATE -> {
                    // Na criação, monta a entidade e mantém o ID do evento para suportar reentregas.
                    ActivityWritePayload createDto = mapper.convertValue(
                            requirePayload(event),
                            ActivityWritePayload.class
                    );
                    Activity activity = activityMapper.activityEntity(event, createDto);
                    activity.setId(requireId(event));
                    if (event.getOperationId() != null) {
                        activity.setAppliedOperationIds(java.util.List.of(event.getOperationId()));
                    }
                    activityKafkaPersistenceService.saveActivityKafka(activity, createDto);
                    logger.atInfo().addKeyValue("operation", "create").log("Activity event processed");
                }
                case UPDATE -> {
                    // Na atualização, o serviço localiza a entidade existente pelo ID e proprietário.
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
            operationTrackingService.complete(event);
            logger.atInfo().addKeyValue("operationId", event.getOperationId()).log("Activity operation processed");
        } catch (RuntimeException e) {
            try {
                operationTrackingService.uncertain(event);
            } catch (RuntimeException statusFailure) {
                e.addSuppressed(statusFailure);
            }
            throw e;
        }
    }

    /** Consome logs de auditoria, normaliza a rota e protege a mensagem de erro antes de salvar. */
    @KafkaListener(
            topics = "#{@kafkaSettings.topic(T(com.exemple.activity.enums.KafkaConfigEnum).LOGS)}",
            groupId = "#{@kafkaSettings.group(T(com.exemple.activity.enums.KafkaConfigEnum).LOGS)}"
    )
    public void consumeLog(String message) {
        // Converte o payload de auditoria e normaliza a rota antes de gravá-lo.
        ActivityEvent event = readEvent(message);
        ActivityLog dto = mapper.convertValue(requirePayload(event), ActivityLog.class);
        ActivityLog log = activityMapper.toActivityLog(event, dto);
        log.setRoute(AuditRoute.normalize(log.getRoute()));
        if ("ERROR".equals(log.getStatus())) {
            // Não persiste detalhes de erro recebidos pela mensagem.
            log.setErrorMessage("Falha na operação");
        }
        activityKafkaPersistenceService.saveLogKafka(log);
        logger.atInfo().addKeyValue("operation", "audit").log("Audit event processed");
    }

    /** Desserializa a mensagem JSON e exige que contenha um tipo de evento. */
    private ActivityEvent readEvent(String message) {
        try {
            // O JSON precisa representar um evento com tipo para o consumidor poder encaminhá-lo.
            ActivityEvent event = mapper.readValue(message, ActivityEvent.class);
            if (event == null || event.getEventType() == null) {
                throw new IllegalArgumentException("Mensagem Kafka sem evento ou tipo de evento");
            }
            return event;
        } catch (java.io.IOException e) {
            // Expõe uma falha de formato ao processamento do listener, em vez de aceitar dados incompletos.
            throw new IllegalArgumentException("Mensagem Kafka contém JSON inválido", e);
        }
    }

    /** Exige o payload necessário para converter o evento recebido. */
    private Object requirePayload(ActivityEvent event) {
        if (event.getPayload() == null) {
            throw new IllegalArgumentException("Evento Kafka sem payload");
        }
        return event.getPayload();
    }

    /** Exige um ID não vazio para o evento de criação. */
    private String requireId(ActivityEvent event) {
        if (event.getId() == null || event.getId().isBlank()) {
            throw new IllegalArgumentException("Evento de atividade sem ID");
        }
        return event.getId();
    }
}