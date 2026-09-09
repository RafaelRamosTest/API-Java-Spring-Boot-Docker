package com.exemple.activity.audit;

import com.exemple.activity.dto.*;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.producer.ActivityProducer;
import io.hypersistence.tsid.TSID;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

@Component
public class AuditLogPublisher {

    private final ActivityProducer activityProducer;

    public AuditLogPublisher(ActivityProducer activityProducer) {
        this.activityProducer = activityProducer;
    }

    // 🟢 Log de Sucesso
    public void publishSuccessLogCreate(String userId, String route, ActivityCreateRequest activityCreateRequest) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityCreateRequest.id())
                .eventType("CREATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("SUCCESS")
                .payload(activityCreateRequest)
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.CREATE);
        /*ActivityEvent logEvent = ActivityEvent.builder()
                .id(logId)
                .eventType(ActivityEvent.EventType.CREATE)
                .userId(userId)
                .payload(successLog)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, logEvent);*/
        System.out.println("✅ Cadastro publicado nos tópicos do Kafka com ID: " + activityCreateRequest.id());
    }

    public void publishSuccessLogUpdate(String userId, String route, String activityId, ActivityUpdateRequest activityUpdateRequest) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityId)
                .eventType("UPDATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("SUCCESS")
                .payload(activityUpdateRequest)
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.UPDATE);
        /*ActivityEvent logEvent = ActivityEvent.builder()
                .id(logId)
                .eventType(ActivityEvent.EventType.UPDATE)
                .userId(userId)
                .payload(successLog)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, logEvent);*/
        System.out.println("✅ UPDATE enviado com sucesso para os tópicos ATIVIDADES e LOGS | ID: " + activityId);
    }

    public void publishSuccessExternal(String userId, String route, int totalRecords, List<ActivityResponseExternal> activities) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .eventType("READ")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("SUCCESS")
                .totalRecordsConsulted(totalRecords)
                .activities(activities)
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.READ);
    }

    public void publishSuccessInternal(String userId, String route, int totalRecords, List<ActivityResponseInternal> activities) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .eventType("READ")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("SUCCESS")
                .totalRecordsConsulted(totalRecords)
                .activitiesInternal(activities)
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.READ);
    }

    // 🔴 Log de Erro Unificado
    public void publishErrorLog(Exception e, String userId, String route, String defaultErrorPrefix) {
        int httpStatus = 500;
        String errorMessage = defaultErrorPrefix + ": " + e.getMessage();

        if (e instanceof HttpStatusCodeException httpEx) {
            httpStatus = httpEx.getStatusCode().value();
            String body = httpEx.getResponseBodyAsString();
            errorMessage = body.isEmpty() ? httpEx.getMessage() : body;
            System.err.println("❌ Erro HTTP " + httpStatus + ": " + errorMessage);
        } else {
            System.err.println("❌ " + defaultErrorPrefix + ": " + e.getMessage());
        }

        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog errorLog = ActivityLog.builder()
                .id(logId)
                .eventType("READ")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(httpStatus)
                .status("ERROR")
                .totalRecordsConsulted(0)
                .activities(Collections.emptyList())
                .errorMessage(errorMessage)
                .build();

        publishEvent(logId, errorLog, ActivityEvent.EventType.READ);
    }

    public void publishHttpErrorLog(HttpStatusCodeException e, String userId, String route) {
        String logId = String.valueOf(io.hypersistence.tsid.TSID.fast().toLong());

        ActivityLog errorLog = ActivityLog.builder()
                .id(logId)
                .eventType("READ")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(e.getStatusCode().value())
                .status("ERROR")
                .totalRecordsConsulted(0)
                .activities(Collections.emptyList())
                .errorMessage(e.getResponseBodyAsString().isEmpty() ? e.getMessage() : e.getResponseBodyAsString())
                .build();

        publishEvent(logId, errorLog, ActivityEvent.EventType.READ);
    }

    private void publishEvent(String logId, ActivityLog log, ActivityEvent.EventType eventType) {
        ActivityEvent event = ActivityEvent.builder()
                .id(logId)
                .eventType(eventType)
                .userId(log.getUserId())
                .payload(log)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, event);
    }

    public void publishErrorLogCreate(Exception e, String userId, String route, ActivityCreateRequest activity) {
        System.err.println("❌ Erro ao publicar evento de cadastro: " + e.getMessage());

        ActivityLog errorLog = ActivityLog.builder()
                .activityId(activity.id())
                .eventType("CREATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(500)
                .status("ERROR")
                .errorMessage("Falha no cadastro: " + e.getMessage())
                .payload(activity)
                .build();

        publishWriteEvent(activity.id(), userId, ActivityEvent.EventType.CREATE, errorLog);

    }

    public void publishErrorLogUpdate(Exception e, String userId, String route, String activityId, ActivityUpdateRequest request) {
        System.err.println("❌ Erro ao processar atualização: " + e.getMessage());

        ActivityLog errorLog = ActivityLog.builder()
                .activityId(activityId)
                .eventType("UPDATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(500)
                .status("ERROR")
                .errorMessage("Falha no update: " + e.getMessage())
                .payload(request)
                .build();

        publishWriteEvent(activityId, userId, ActivityEvent.EventType.UPDATE, errorLog);

    }

    private void publishWriteEvent(String activityId, String userId, ActivityEvent.EventType eventType , ActivityLog errorLog) {
        ActivityEvent errorEvent = ActivityEvent.builder()
                .id(activityId)
                .eventType(eventType)
                .userId(userId)
                .payload(errorLog)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, errorEvent);
    }
}
