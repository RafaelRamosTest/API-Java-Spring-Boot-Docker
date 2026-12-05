package com.exemple.activity.service;

import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.repository.ActivityLogRepository;
import com.exemple.activity.repository.ActivityRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ActivityKafkaPersistenceService {

    private static final Logger logger = LoggerFactory.getLogger(ActivityKafkaPersistenceService.class);
    private final ActivityMapper activityMapper;
    private final ActivityTitleCipher titleCipher;
    private final ActivityRepository activityRepository;
    private final ActivityLogRepository activityLogRepository;
    private final ActivityCache activityCache;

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
}
