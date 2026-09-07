package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.dto.*;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.repository.ActivityLogRepository;
import lombok.RequiredArgsConstructor; // 👈 Import do Lombok
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Collections;

@Service
@RequiredArgsConstructor // 👈 Gera o construtor automaticamente para todos os campos final
public class ActivityService {

    private static final String url = "https://fakerestapi.azurewebsites.net/api/v1/Activities";
    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private final ActivityMapper activityMapper;
    private final AuditLogPublisher auditLogPublisher;
    private final ActivityEventPublisher activityEventPublisher;

    private final ActivityProducer activityProducer;
    private final ActivityRepository activityRepository;
    private final ActivityLogRepository activityLogRepository;

    // --- FLUXO DO GET ---
    public List<ActivityResponseExternal> listAllActivitiesExternal(String userId, String route) {
        try {
            ResponseEntity<ActivityResponseExternal[]> responseEntity = restTemplate.getForEntity(url, ActivityResponseExternal[].class);

            ActivityResponseExternal[] body = responseEntity.getBody();
            List<ActivityResponseExternal> activities = body != null ? Arrays.asList(body) : Collections.emptyList();

            auditLogPublisher.publishSuccessExternal(userId, route, activities.size(), activities);

            System.out.println("✅ Consulta de atividades realizada com sucesso. Total: " + activities.size());
            return activities;

        } catch (HttpStatusCodeException e) {
            int httpStatus = e.getStatusCode().value();
            System.err.println("❌ Erro HTTP " + httpStatus + " da API externa: " + e.getMessage());

            String logId = String.valueOf(io.hypersistence.tsid.TSID.fast().toLong());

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
                    .errorMessage(e.getResponseBodyAsString().isEmpty() ? e.getMessage() : e.getResponseBodyAsString())
                    .build();

            ActivityEvent errorEvent = ActivityEvent.builder()
                    .id(logId)
                    .eventType(ActivityEvent.EventType.READ)
                    .userId(userId)
                    .payload(errorLog)
                    .build();

            activityProducer.publishEvent(KafkaConfigEnum.LOGS, errorEvent);
            throw e;

        } catch (Exception e) {
            System.err.println("❌ Erro de conexão/infraestrutura: " + e.getMessage());
            auditLogPublisher.publishErrorLog(e, userId, route, "Falha na consulta ao banco");

            throw e;
        }
    }

    public List<ActivityResponseInternal> listAllActivitiesInternal(String userId, String route) {
        try {
            List<Activity> entities = activityRepository.findAll(
                    Sort.by(Sort.Direction.DESC, "timestamp")
            );

            List<ActivityResponseInternal> responseList = activityMapper.toActivityResponseInternalList(entities);

            auditLogPublisher.publishSuccessInternal(userId, route, responseList.size(), responseList);

            System.out.println("✅ Consulta de atividades realizada com sucesso. Total: " + responseList.size());
            return responseList;

        } catch (HttpStatusCodeException e) {
            int httpStatus = e.getStatusCode().value();
            System.err.println("❌ Erro HTTP " + httpStatus + " da API externa: " + e.getMessage());

            String logId = String.valueOf(io.hypersistence.tsid.TSID.fast().toLong());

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
                    .errorMessage(e.getResponseBodyAsString().isEmpty() ? e.getMessage() : e.getResponseBodyAsString())
                    .build();

            ActivityEvent errorEvent = ActivityEvent.builder()
                    .id(logId)
                    .eventType(ActivityEvent.EventType.READ)
                    .userId(userId)
                    .payload(errorLog)
                    .build();

            activityProducer.publishEvent(KafkaConfigEnum.LOGS, errorEvent);
            throw e;

        } catch (Exception e) {
            System.err.println("❌ Erro ao consultar atividades no MongoDB: " + e.getMessage());
            auditLogPublisher.publishErrorLog(e, userId, route, "Falha na consulta ao banco");

            throw new RuntimeException("Erro ao buscar atividades no banco de dados", e);
        }
    }

    // --- FLUXO DO POST ---
    public ActivityCreateRequest createActivity(ActivityCreateRequest activity, String userId, String route) {
        if (activity.id() == null || activity.id().isBlank()) {
            activity = new ActivityCreateRequest(
                    String.valueOf(io.hypersistence.tsid.TSID.fast().toLong()),
                    activity.title(),
                    activity.completed()
            );
        }

        try {
            // 1. Evento do Domínio (Tópico ATIVIDADES -> Salva na coleção 'activities')
            activityEventPublisher.publishCreate(userId, activity);

            // 2. Evento de Auditoria (Tópico LOGS -> Salva na coleção 'activity_logs')
            auditLogPublisher.publishSuccessLogCreate(userId, route, activity);

            System.out.println("✅ Cadastro publicado nos tópicos do Kafka com ID: " + activity.id());
            return activity;

        } catch (Exception e) {
            // 3. Em caso de falha, publica apenas no tópico de LOGS
            auditLogPublisher.publishErrorLogCreate(e, userId, route, activity);

            throw new RuntimeException("Erro ao processar cadastro da atividade: " + e.getMessage(), e);
        }
    }

    // --- FLUXO DO PUT ---
    public ActivityUpdateRequest updateActivity(String id, ActivityUpdateRequest request, String userId, String route) {
        try {
            // 1. Evento do Domínio (Tópico ATIVIDADES -> Atualiza na coleção 'activities')
            activityEventPublisher.publishUpdate(userId, id, request);

            // 2. Evento de Auditoria (Tópico LOGS -> Salva na coleção 'activity_logs')
            auditLogPublisher.publishSuccessLogUpdate(userId, route, id, request);

            System.out.println("✅ UPDATE enviado com sucesso para os tópicos ATIVIDADES e LOGS | ID: " + id);
            return request;

        } catch (Exception e) {
            // 3. Em caso de falha, publica apenas no tópico de LOGS
            auditLogPublisher.publishErrorLogUpdate(e, userId, route, id, request);

            throw new RuntimeException("Erro ao processar atualização da atividade: " + e.getMessage(), e);
        }
    }

    // --- CONSUMERS (Salvam no Mongo) ---

    public void saveActivityKafka(Activity activity) {
        activityRepository.save(activity);
        System.out.println("✅ [MongoDB] Cadastro salvo na collection 'activities' para o usuário: " + activity.getUserId());
    }

    public void saveLogKafka(ActivityLog log) {
        activityLogRepository.save(log);
        System.out.println("✅ [MongoDB] Log de consulta salvo na collection 'activity_logs'");
    }

    public void updateActivityKafka(ActivityEvent event, ActivityUpdateRequest dto) {
        Activity existingActivity = activityRepository.findById(Long.valueOf(event.getId()))
                .orElseThrow(() -> new RuntimeException("Atividade não encontrada no MongoDB com ID: " + event.getId()));

        activityMapper.updateEntityFromDto(event, dto, existingActivity);

        activityRepository.save(existingActivity);

        System.out.println("✅ [MongoDB] Atividade atualizada com sucesso. ID: " + event.getId()
                + " | Usuário: " + existingActivity.getUserId()
                + " | Atualizado em: " + existingActivity.getTimestampUpdate());
    }
}