package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.crypto.ActivityTitleCipher;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Collections;

@Service
@RequiredArgsConstructor // 👈 Gera o construtor automaticamente para todos os campos final
public class ActivityService {

    private static final Logger logger = LoggerFactory.getLogger(ActivityService.class);
    private static final String url = "https://fakerestapi.azurewebsites.net/api/v1/Activities";
    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    private final ActivityMapper activityMapper;
    private final ActivityTitleCipher titleCipher;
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

            auditLogPublisher.publishSuccess(userId, route, activities.size(), null);

            System.out.println("✅ Consulta de atividades realizada com sucesso. Total: " + activities.size());
            return activities;

        } catch (HttpStatusCodeException e) {
            System.err.println("❌ Erro HTTP " + e.getStatusCode().value() + " da API externa: " + e.getMessage());

            auditLogPublisher.publishHttpErrorLog(e, userId, route);

            throw e;

        } catch (Exception e) {
            System.err.println("❌ Erro de conexão/infraestrutura: " + e.getMessage());

            auditLogPublisher.publishErrorLog(e, userId, route, "Falha na consulta ao banco");

            throw e;
        }
    }

    public List<ActivityResponseInternal> listAllActivitiesInternal(String userId, String route) {
        try {
            List<Activity> entities = activityRepository.findAllByUserId(
                    userId,
                    Sort.by(Sort.Direction.DESC, "timestamp")
            );

            List<ActivityResponseInternal> responseList = entities.stream()
                    .map(this::toInternalResponse)
                    .toList();

            auditLogPublisher.publishSuccess(userId, route, responseList.size(), null);

            System.out.println("✅ Consulta de atividades realizada com sucesso. Total: " + responseList.size());
            return responseList;

        } catch (HttpStatusCodeException e) {
            System.err.println("❌ Erro HTTP " + e.getStatusCode().value() + " da API externa: " + e.getMessage());

            auditLogPublisher.publishHttpErrorLog(e, userId, route);

            throw e;

        } catch (Exception e) {
            System.err.println("❌ Erro ao consultar atividades no MongoDB: " + e.getMessage());
            auditLogPublisher.publishErrorLog(e, userId, route, "Falha na consulta ao banco");

            throw new RuntimeException("Erro ao buscar atividades no banco de dados", e);
        }
    }

    public ActivityResponseInternal getActivityById(String id, String userId, String route) {
        Activity activity = activityRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Atividade não encontrada com ID: " + id
                ));

        ActivityResponseInternal response = toInternalResponse(activity);
        auditLogPublisher.publishSuccess(userId, route, 1, id);
        return response;
    }

    // --- FLUXO DO POST ---
    public ActivityCreateRequest createActivity(ActivityCreateRequest activity, String userId, String route) {
        activity = new ActivityCreateRequest(
                String.valueOf(io.hypersistence.tsid.TSID.fast().toLong()),
                activity.title(),
                activity.completed()
        );
        ActivityCreateRequest createdActivity = activity;

        try {
            // 1. Evento do Domínio (Tópico ATIVIDADES -> Salva na coleção 'activities')
            activityEventPublisher.publishCreate(userId, createdActivity);
        } catch (RuntimeException e) {
            try {
                auditLogPublisher.publishErrorLogCreate(e, userId, route, createdActivity.id());
            } catch (RuntimeException auditException) {
                e.addSuppressed(auditException);
            }
            throw new IllegalStateException("Falha ao confirmar o cadastro no Kafka", e);
        }

        publishAcceptedAudit(
                () -> auditLogPublisher.publishAcceptedLogCreate(userId, route, createdActivity.id()),
                createdActivity.id()
        );
        System.out.println("✅ Cadastro aceito pelo Kafka com ID: " + createdActivity.id());
        return createdActivity;
    }

    // --- FLUXO DO PUT ---
    public ActivityUpdateRequest updateActivity(String id, ActivityUpdateRequest request, String userId, String route) {
        activityRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Atividade não encontrada com ID: " + id
                ));

        try {
            // 1. Evento do Domínio (Tópico ATIVIDADES -> Atualiza na coleção 'activities')
            activityEventPublisher.publishUpdate(userId, id, request);
        } catch (RuntimeException e) {
            try {
                auditLogPublisher.publishErrorLogUpdate(e, userId, route, id);
            } catch (RuntimeException auditException) {
                e.addSuppressed(auditException);
            }
            throw new IllegalStateException("Falha ao confirmar a atualização no Kafka", e);
        }

        publishAcceptedAudit(
                () -> auditLogPublisher.publishAcceptedLogUpdate(userId, route, id),
                id
        );
        System.out.println("✅ Evento de atualização aceito pelo Kafka. ID: " + id);
        return request;
    }

    private void publishAcceptedAudit(Runnable auditAction, String activityId) {
        try {
            auditAction.run();
        } catch (RuntimeException e) {
            logger.error("Evento de atividade aceito pelo Kafka, mas falhou a publicação da auditoria. id={}",
                    activityId, e);
        }
    }

    // --- CONSUMERS (Salvam no Mongo) ---

    public void saveActivityKafka(Activity activity, ActivityWritePayload payload) {
        if (activity.getId() == null || activity.getId().isBlank()
                || activity.getUserId() == null || activity.getUserId().isBlank()) {
            throw new IllegalArgumentException("Atividade do evento Kafka precisa de ID e userId");
        }

        var existingActivity = activityRepository.findById(activity.getId());
        if (existingActivity.isPresent()) {
            if (activity.getUserId().equals(existingActivity.get().getUserId())) {
                return;
            }
            throw new IllegalStateException("O ID da atividade já pertence a outro usuário");
        }

        String encryptedTitle = encryptedTitle(payload, activity.getId(), activity.getUserId());
        if (encryptedTitle == null) {
            throw new IllegalArgumentException("Evento de cadastro sem título");
        }
        activity.setTitle(null);
        activity.setEncryptedTitle(encryptedTitle);
        activityRepository.insert(activity);
        System.out.println("✅ [MongoDB] Cadastro salvo na collection 'activities' para o usuário: " + activity.getUserId());
    }

    public void saveLogKafka(ActivityLog log) {
        activityLogRepository.save(log);
        System.out.println("✅ [MongoDB] Log de consulta salvo na collection 'activity_logs'");
    }

    public void updateActivityKafka(ActivityEvent event, ActivityWritePayload dto) {
        if (event.getId() == null || event.getId().isBlank()
                || event.getUserId() == null || event.getUserId().isBlank()) {
            throw new IllegalArgumentException("O evento de atualização precisa de ID e userId válidos");
        }
        if (dto == null) {
            throw new IllegalArgumentException("O evento de atualização não contém payload válido");
        }

        Activity existingActivity = activityRepository.findByIdAndUserId(event.getId(), event.getUserId())
                .orElseThrow(() -> new RuntimeException("Atividade não encontrada no MongoDB com ID: " + event.getId()));

        String encryptedTitle = encryptedTitle(dto, event.getId(), event.getUserId());
        if (encryptedTitle == null && existingActivity.getEncryptedTitle() == null
                && existingActivity.getTitle() != null) {
            encryptedTitle = titleCipher.encrypt(existingActivity.getTitle(), event.getId(), event.getUserId());
        }
        activityMapper.updateEntityFromDto(event, dto, existingActivity);
        if (encryptedTitle != null) {
            existingActivity.setEncryptedTitle(encryptedTitle);
            existingActivity.setTitle(null);
        }

        activityRepository.save(existingActivity);

        System.out.println("✅ [MongoDB] Atividade atualizada com sucesso. ID: " + event.getId()
                + " | Usuário: " + existingActivity.getUserId()
                + " | Atualizado em: " + existingActivity.getTimestampUpdate());
    }

    private String encryptedTitle(ActivityWritePayload payload, String id, String userId) {
        if (payload.title() != null && payload.encryptedTitle() != null) {
            throw new IllegalArgumentException("Evento contém dois títulos");
        }
        if (payload.encryptedTitle() != null) {
            titleCipher.decrypt(payload.encryptedTitle(), id, userId);
            return payload.encryptedTitle();
        }
        return titleCipher.encrypt(payload.title(), id, userId);
    }

    private ActivityResponseInternal toInternalResponse(Activity activity) {
        ActivityResponseInternal response = activityMapper.toActivityResponseInternal(activity);
        if (activity.getEncryptedTitle() != null) {
            response.setTitle(titleCipher.decrypt(activity.getEncryptedTitle(), activity.getId(), activity.getUserId()));
        }
        return response;
    }
}