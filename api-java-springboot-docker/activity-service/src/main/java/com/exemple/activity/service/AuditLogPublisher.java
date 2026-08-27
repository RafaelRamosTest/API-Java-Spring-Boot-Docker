package com.exemple.activity.service;

import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.dto.ActivityResponseInternal;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.service.ActivityProducer;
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

        publishEvent(logId, successLog);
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

        publishEvent(logId, successLog);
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

        publishEvent(logId, errorLog);
    }

    private void publishEvent(String logId, ActivityLog log) {
        ActivityEvent event = ActivityEvent.builder()
                .id(logId)
                .eventType(ActivityEvent.EventType.READ)
                .userId(log.getUserId())
                .payload(log)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, event);
    }
}
