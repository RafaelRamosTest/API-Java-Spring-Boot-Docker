package com.exemple.activity.audit;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.producer.ActivityProducer;
import io.hypersistence.tsid.TSID;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.time.Instant;

@Component
public class AuditLogPublisher {

    private final ActivityProducer activityProducer;

    public AuditLogPublisher(ActivityProducer activityProducer) {
        this.activityProducer = activityProducer;
    }

    public void publishAcceptedLogCreate(String userId, String route, String activityId) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityId)
                .eventType("CREATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("ACCEPTED")
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.CREATE);
        System.out.println("✅ Evento de cadastro aceito pelo Kafka. ID: " + activityId);
    }

    public void publishAcceptedLogUpdate(String userId, String route, String activityId) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityId)
                .eventType("UPDATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("ACCEPTED")
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.UPDATE);
        System.out.println("✅ Evento de atualização aceito pelo Kafka. ID: " + activityId);
    }

    public void publishSuccess(String userId, String route, int totalRecords, String activityId) {
        String logId = String.valueOf(TSID.fast().toLong());

        ActivityLog successLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityId)
                .eventType("READ")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(200)
                .status("SUCCESS")
                .totalRecordsConsulted(totalRecords)
                .build();

        publishEvent(logId, successLog, ActivityEvent.EventType.READ);
    }

    // 🔴 Log de Erro Unificado
    public void publishErrorLog(Exception e, String userId, String route, String defaultErrorPrefix) {
        int httpStatus = 500;
        if (e instanceof HttpStatusCodeException httpEx) {
            httpStatus = httpEx.getStatusCode().value();
            System.err.println("❌ Erro HTTP " + httpStatus);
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
                .errorMessage("Falha na operação")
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
                .errorMessage("Falha na operação")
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

    public void publishErrorLogCreate(Exception e, String userId, String route, String activityId) {
        System.err.println("❌ Erro ao publicar evento de cadastro: " + e.getMessage());

        String logId = String.valueOf(TSID.fast().toLong());
        ActivityLog errorLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityId)
                .eventType("CREATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(500)
                .status("ERROR")
                .errorMessage("Falha na operação")
                .build();

        publishWriteEvent(logId, userId, ActivityEvent.EventType.CREATE, errorLog);

    }

    public void publishErrorLogUpdate(Exception e, String userId, String route, String activityId) {
        System.err.println("❌ Erro ao processar atualização: " + e.getMessage());

        String logId = String.valueOf(TSID.fast().toLong());
        ActivityLog errorLog = ActivityLog.builder()
                .id(logId)
                .activityId(activityId)
                .eventType("UPDATE")
                .userId(userId)
                .route(route)
                .timestamp(Instant.now())
                .statusCode(500)
                .status("ERROR")
                .errorMessage("Falha na operação")
                .build();

        publishWriteEvent(logId, userId, ActivityEvent.EventType.UPDATE, errorLog);

    }

    private void publishWriteEvent(String logId, String userId, ActivityEvent.EventType eventType, ActivityLog errorLog) {
        ActivityEvent errorEvent = ActivityEvent.builder()
                .id(logId)
                .eventType(eventType)
                .userId(userId)
                .payload(errorLog)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, errorEvent);
    }
}
