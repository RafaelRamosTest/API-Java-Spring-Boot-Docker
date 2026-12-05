package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.*;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.repository.ActivityRepository;
import lombok.RequiredArgsConstructor; // 👈 Import do Lombok
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

@Service
@RequiredArgsConstructor // 👈 Gera o construtor automaticamente para todos os campos final
public class ActivityService {

    private static final Logger logger = LoggerFactory.getLogger(ActivityService.class);
    private static final int PAGE_SIZE = 10;
    private final ActivityMapper activityMapper;
    private final ActivityTitleCipher titleCipher;
    private final AuditLogPublisher auditLogPublisher;
    private final ActivityEventPublisher activityEventPublisher;

    private final ActivityRepository activityRepository;
    private final ActivityCache activityCache;
    private final ExternalActivityClient externalActivityClient;

    // --- FLUXO DO GET ---
    public List<ActivityResponseExternal> listAllActivitiesExternal(String userId, String route) {
        List<ActivityResponseExternal> activities = activityCache.external(userId, externalActivityClient::listActivities);
        auditLogPublisher.publishSuccess(userId, route, activities.size(), null);
        logger.atInfo().addKeyValue("operation", "list_external_activities")
                .addKeyValue("total", activities.size()).log("Activities retrieved");
        return activities;
    }

    public ActivityListResponse listAllActivitiesInternal(String userId, String route, int page) {
        if (page < 0) {
            throw new IllegalArgumentException("page must not be negative");
        }
        var cachedPage = activityCache.internalPage(userId, page, PAGE_SIZE, () ->
                activityRepository.findAllByUserId(userId, PageRequest.of(page, PAGE_SIZE,
                        Sort.by(Sort.Order.desc("timestamp"), Sort.Order.desc("id")))));
        List<ActivityResponseInternal> responseList = cachedPage.activities().stream()
                .map(this::toInternalResponse).toList();
        auditLogPublisher.publishSuccess(userId, route, responseList.size(), null);
        logger.atInfo().addKeyValue("operation", "list_internal_activities")
                .addKeyValue("total", responseList.size()).log("Activities retrieved");
        long total = cachedPage.totalElements();
        return new ActivityListResponse(responseList.size(), responseList, page, PAGE_SIZE,
                (int) ((total + PAGE_SIZE - 1) / PAGE_SIZE), total);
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

    private ActivityResponseInternal toInternalResponse(Activity activity) {
        ActivityResponseInternal response = activityMapper.toActivityResponseInternal(activity);
        if (activity.getEncryptedTitle() != null) {
            response.setTitle(titleCipher.decrypt(activity.getEncryptedTitle(), activity.getId(), activity.getUserId()));
        }
        return response;
    }
}