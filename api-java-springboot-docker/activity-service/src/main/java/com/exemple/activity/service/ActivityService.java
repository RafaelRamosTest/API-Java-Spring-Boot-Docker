package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.*;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.ResourceNotFoundException;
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
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Collections;
import java.util.UUID;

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
    private final ActivityCache activityCache;

    // --- FLUXO DO GET ---
    public List<ActivityResponseExternal> listAllActivitiesExternal(String userId, String route) {
        List<ActivityResponseExternal> activities = activityCache.external(userId, () -> {
            ResponseEntity<ActivityResponseExternal[]> responseEntity;
            try {
                responseEntity = restTemplate.getForEntity(url, ActivityResponseExternal[].class);
            } catch (RestClientException e) {
                throw new DependencyUnavailableException("Falha ao consultar API externa", e);
            }
            ActivityResponseExternal[] body = responseEntity.getBody();
            return body != null ? Arrays.asList(body) : Collections.emptyList();
        });
        auditLogPublisher.publishSuccess(userId, route, activities.size(), null);
        logger.atInfo().addKeyValue("operation", "list_external_activities")
                .addKeyValue("total", activities.size()).log("Activities retrieved");
        return activities;
    }

    public List<ActivityResponseInternal> listAllActivitiesInternal(String userId, String route) {
        List<Activity> entities = activityCache.internal(userId, "all", "", () ->
                activityRepository.findAllByUserId(userId, Sort.by(Sort.Direction.DESC, "timestamp")));
        List<ActivityResponseInternal> responseList = entities.stream()
                .map(this::toInternalResponse).toList();
        auditLogPublisher.publishSuccess(userId, route, responseList.size(), null);
        logger.atInfo().addKeyValue("operation", "list_internal_activities")
                .addKeyValue("total", responseList.size()).log("Activities retrieved");
        return responseList;
    }

    public ActivityResponseInternal getActivityById(String id, String userId, String route) {
        Activity activity = activityCache.internal(userId, "id", id, () -> List.of(
                activityRepository.findByIdAndUserId(id, userId)
                        .orElseThrow(ResourceNotFoundException::new))).get(0);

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
        } catch (DependencyUnavailableException e) {
            throw new DependencyUnavailableException("Falha ao confirmar o cadastro no Kafka", e, createdActivity.id());
        }

        publishAcceptedAudit(() -> auditLogPublisher.publishAcceptedLogCreate(userId, route, createdActivity.id()));
        logger.atInfo().addKeyValue("operation", "create").log("Activity event confirmed");
        return createdActivity;
    }

    // --- FLUXO DO PUT ---
    public ActivityUpdateRequest updateActivity(String id, ActivityUpdateRequest request, String userId, String route) {
        activityRepository.findByIdAndUserId(id, userId)
                .orElseThrow(ResourceNotFoundException::new);

        activityEventPublisher.publishUpdate(userId, id, request);

        publishAcceptedAudit(() -> auditLogPublisher.publishAcceptedLogUpdate(userId, route, id));
        logger.atInfo().addKeyValue("operation", "update").log("Activity event confirmed");
        return request;
    }

    private void publishAcceptedAudit(Runnable auditAction) {
        try {
            auditAction.run();
        } catch (RuntimeException e) {
            logger.atError().addKeyValue("errorType", e.getClass().getName())
                    .log("Activity event confirmed but audit publication failed");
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
        String previousListRevision = activityCache.listRevisionBeforeWrite(activity.getUserId());
        activity.setTitle(null);
        activity.setEncryptedTitle(encryptedTitle);
        activity.setCacheRevision(UUID.randomUUID().toString());
        activityRepository.insert(activity);
        activityCache.invalidateList(activity.getUserId(), previousListRevision);
        logger.atInfo().addKeyValue("operation", "create").log("Activity persisted");
    }

    public void saveLogKafka(ActivityLog log) {
        activityLogRepository.save(log);
        logger.atInfo().addKeyValue("operation", "audit").log("Audit record persisted");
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
        String previousRevision = existingActivity.getCacheRevision();
        String previousListRevision = activityCache.listRevisionBeforeWrite(event.getUserId());
        activityMapper.updateEntityFromDto(event, dto, existingActivity);
        if (encryptedTitle != null) {
            existingActivity.setEncryptedTitle(encryptedTitle);
            existingActivity.setTitle(null);
        }

        existingActivity.setCacheRevision(UUID.randomUUID().toString());
        activityRepository.save(existingActivity);
        activityCache.invalidateActivity(event.getUserId(), event.getId(), previousRevision);
        activityCache.invalidateList(event.getUserId(), previousListRevision);

        logger.atInfo().addKeyValue("operation", "update").log("Activity persisted");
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