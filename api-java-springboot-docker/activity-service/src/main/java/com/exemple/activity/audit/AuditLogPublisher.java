package com.exemple.activity.audit;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.producer.ActivityProducer;
import io.hypersistence.tsid.TSID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.time.Instant;

/** Cria eventos de auditoria de leituras e escritas e os envia ao tópico Kafka de logs. */
@Component
public class AuditLogPublisher {

    private static final Logger log = LoggerFactory.getLogger(AuditLogPublisher.class);
    private final ActivityProducer activityProducer;

    /** Recebe o produtor responsável por confirmar a publicação dos eventos. */
    public AuditLogPublisher(ActivityProducer activityProducer) {
        this.activityProducer = activityProducer;
    }

    /** Registra que o evento de criação foi aceito, sem afirmar que já foi persistido. */
    public void publishAcceptedLogCreate(String userId, String route, String activityId) {
        String logId = String.valueOf(TSID.fast().toLong());

        // ACCEPTED indica aceitação para processamento, não confirmação de persistência no banco.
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
        log.atInfo().addKeyValue("operation", "audit_create").log("Audit event confirmed");
    }

    /** Registra que o evento de atualização foi aceito para processamento. */
    public void publishAcceptedLogUpdate(String userId, String route, String activityId) {
        String logId = String.valueOf(TSID.fast().toLong());

        // A auditoria registra a atualização aceita, que ainda será processada pelo consumidor.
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
        log.atInfo().addKeyValue("operation", "audit_update").log("Audit event confirmed");
    }

    /** Publica uma auditoria de leitura bem-sucedida com a quantidade de registros consultados. */
    public void publishSuccess(String userId, String route, int totalRecords, String activityId) {
        String logId = String.valueOf(TSID.fast().toLong());

        // Registra o resultado da leitura e a quantidade consultada, sem armazenar os dados retornados.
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
    /** Publica uma falha de leitura com mensagem genérica e status HTTP quando disponível. */
    public void publishErrorLog(Exception e, String userId, String route, String defaultErrorPrefix) {
        // Preserva o status de erros HTTP; para outras exceções, utiliza erro interno.
        int httpStatus = 500;
        if (e instanceof HttpStatusCodeException httpEx) {
            httpStatus = httpEx.getStatusCode().value();
        }
        log.atWarn().addKeyValue("operation", "audit_read_error")
                .addKeyValue("httpStatus", httpStatus)
                .addKeyValue("errorType", e.getClass().getName()).log("Publishing error audit");

        String logId = String.valueOf(TSID.fast().toLong());

        // Usa mensagem genérica para não incluir detalhes da exceção no evento de auditoria.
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

    /** Publica uma falha de leitura usando o status da resposta HTTP recebida. */
    public void publishHttpErrorLog(HttpStatusCodeException e, String userId, String route) {
        String logId = String.valueOf(io.hypersistence.tsid.TSID.fast().toLong());

        // Guarda o status HTTP, mas não o corpo da resposta nem detalhes potencialmente sensíveis.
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

    /** Encapsula um registro de auditoria em um evento e o envia ao tópico de logs. */
    private void publishEvent(String logId, ActivityLog log, ActivityEvent.EventType eventType) {
        // O envelope identifica o evento e leva o registro ao tópico específico de logs.
        ActivityEvent event = ActivityEvent.builder()
                .id(logId)
                .eventType(eventType)
                .userId(log.getUserId())
                .payload(log)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, event);
    }

    /** Publica uma auditoria de falha na publicação do evento de criação. */
    public void publishErrorLogCreate(Exception e, String userId, String route, String activityId) {
        // O log técnico registra o tipo da falha, enquanto a auditoria recebe uma mensagem genérica.
        log.atError().addKeyValue("operation", "create")
                .addKeyValue("errorType", e.getClass().getName()).log("Failed to publish activity event");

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

    /** Publica uma auditoria de falha na publicação do evento de atualização. */
    public void publishErrorLogUpdate(Exception e, String userId, String route, String activityId) {
        // Separa o diagnóstico técnico da mensagem genérica enviada para auditoria.
        log.atError().addKeyValue("operation", "update")
                .addKeyValue("errorType", e.getClass().getName()).log("Failed to publish activity event");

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

    /** Encapsula uma falha de escrita em evento e a envia ao tópico de logs. */
    private void publishWriteEvent(String logId, String userId, ActivityEvent.EventType eventType, ActivityLog errorLog) {
        // Encapsula a falha de escrita no mesmo formato de evento consumido pelo tópico de logs.
        ActivityEvent errorEvent = ActivityEvent.builder()
                .id(logId)
                .eventType(eventType)
                .userId(userId)
                .payload(errorLog)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.LOGS, errorEvent);
    }
}
