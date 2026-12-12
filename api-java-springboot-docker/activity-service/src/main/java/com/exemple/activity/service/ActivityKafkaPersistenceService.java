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
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import java.time.Instant;

import java.util.UUID;

/** Persiste eventos de atividades e auditoria recebidos do Kafka e invalida caches afetados. */
@Service
@RequiredArgsConstructor
public class ActivityKafkaPersistenceService {

    private static final Logger logger = LoggerFactory.getLogger(ActivityKafkaPersistenceService.class);
    private final ActivityMapper activityMapper;
    private final ActivityTitleCipher titleCipher;
    private final ActivityRepository activityRepository;
    private final ActivityLogRepository activityLogRepository;
    private final ActivityCache activityCache;
    private final MongoTemplate mongoTemplate;

    /** Insere uma atividade com título cifrado, ignorando uma repetição do mesmo ID e usuário. */
    public void saveActivityKafka(Activity activity, ActivityWritePayload payload) {
        // O ID e o proprietário identificam a atividade também em reentregas do Kafka.
        if (activity.getId() == null || activity.getId().isBlank()
                || activity.getUserId() == null || activity.getUserId().isBlank()) {
            throw new IllegalArgumentException("Atividade do evento Kafka precisa de ID e userId");
        }

        // Ignora uma criação já persistida para o mesmo usuário, mas rejeita colisão entre usuários.
        var existingActivity = activityRepository.findById(activity.getId());
        if (existingActivity.isPresent()) {
            if (activity.getUserId().equals(existingActivity.get().getUserId())
                    && (activity.getAppliedOperationIds() == null
                    || (existingActivity.get().getAppliedOperationIds() != null
                    && existingActivity.get().getAppliedOperationIds().containsAll(activity.getAppliedOperationIds())))) {
                return;
            }
            throw new IllegalStateException("O ID da atividade já pertence a outro usuário");
        }

        // Persiste apenas o título protegido e atribui uma nova revisão para as leituras em cache.
        String encryptedTitle = encryptedTitle(payload, activity.getId(), activity.getUserId());
        if (encryptedTitle == null) {
            throw new IllegalArgumentException("Evento de cadastro sem título");
        }
        String previousListRevision = activityCache.listRevisionBeforeWrite(activity.getUserId());
        activity.setTitle(null);
        activity.setEncryptedTitle(encryptedTitle);
        activity.setCacheRevision(UUID.randomUUID().toString());
        activityRepository.insert(activity);
        // Após a escrita, remove as listas da revisão antiga; a nova revisão não usa essas chaves.
        activityCache.invalidateList(activity.getUserId(), previousListRevision);
        logger.atInfo().addKeyValue("operation", "create").log("Activity persisted");
    }

    /** Persiste um registro de auditoria recebido pelo consumidor. */
    public void saveLogKafka(ActivityLog log) {
        activityLogRepository.save(log);
        logger.atInfo().addKeyValue("operation", "audit").log("Audit record persisted");
    }

    /** Atualiza a atividade do usuário, protege o título e invalida as revisões anteriores do cache. */
    public void updateActivityKafka(ActivityEvent event, ActivityWritePayload dto) {
        // Valida o envelope e o payload antes de consultar ou alterar o documento.
        if (event.getId() == null || event.getId().isBlank()
                || event.getUserId() == null || event.getUserId().isBlank()) {
            throw new IllegalArgumentException("O evento de atualização precisa de ID e userId válidos");
        }
        if (dto == null) {
            throw new IllegalArgumentException("O evento de atualização não contém payload válido");
        }

        // A busca pelo ID e pelo usuário impede que a atualização alcance uma atividade de outro proprietário.
        Activity existingActivity = activityRepository.findByIdAndUserId(event.getId(), event.getUserId())
                .orElseThrow(() -> new RuntimeException("Atividade não encontrada no MongoDB com ID: " + event.getId()));

        if (event.getOperationId() != null) {
            updateTracked(event, dto, existingActivity);
            return;
        }
        // Se o evento não trouxer título, migra para cifra um título legado ainda em texto claro.
        String encryptedTitle = encryptedTitle(dto, event.getId(), event.getUserId());
        if (encryptedTitle == null && existingActivity.getEncryptedTitle() == null
                && existingActivity.getTitle() != null) {
            encryptedTitle = titleCipher.encrypt(existingActivity.getTitle(), event.getId(), event.getUserId());
        }

        // Guarda as revisões anteriores antes de aplicar os campos recebidos.
        String previousRevision = existingActivity.getCacheRevision();
        String previousListRevision = activityCache.listRevisionBeforeWrite(event.getUserId());
        activityMapper.updateEntityFromDto(event, dto, existingActivity);
        if (encryptedTitle != null) {
            existingActivity.setEncryptedTitle(encryptedTitle);
            existingActivity.setTitle(null);
        }

        // A nova revisão torna as entradas antigas inacessíveis; a invalidação também tenta removê-las.
        existingActivity.setCacheRevision(UUID.randomUUID().toString());
        Update legacyUpdate = new Update().set("timestampUpdate", existingActivity.getTimestampUpdate())
                .set("eventType", existingActivity.getEventType())
                .set("cacheRevision", existingActivity.getCacheRevision());
        if (encryptedTitle != null) legacyUpdate.set("encryptedTitle", encryptedTitle).unset("title");
        if (dto.completed() != null) legacyUpdate.set("completed", dto.completed());
        Query legacyQuery = Query.query(Criteria.where("_id").is(event.getId()).and("userId").is(event.getUserId())
                .and("cacheRevision").is(previousRevision));
        if (mongoTemplate.updateFirst(legacyQuery, legacyUpdate, Activity.class).getMatchedCount() == 0) {
            throw new IllegalStateException("Atividade alterada durante atualização legada");
        }
        activityCache.invalidateActivity(event.getUserId(), event.getId(), previousRevision);
        activityCache.invalidateList(event.getUserId(), previousListRevision);

        logger.atInfo().addKeyValue("operation", "update").log("Activity persisted");
    }

    private void updateTracked(ActivityEvent event, ActivityWritePayload dto, Activity existing) {
        if (existing.getAppliedOperationIds() != null
                && existing.getAppliedOperationIds().contains(event.getOperationId())) return;
        String title = encryptedTitle(dto, event.getId(), event.getUserId());
        boolean migrateLegacyTitle = title == null && existing.getEncryptedTitle() == null
                && existing.getTitle() != null;
        if (migrateLegacyTitle) {
            title = titleCipher.encrypt(existing.getTitle(), event.getId(), event.getUserId());
        }
        String previousListRevision = activityCache.listRevisionBeforeWrite(event.getUserId());
        Update update = new Update().set("eventType", "UPDATE").set("timestampUpdate", Instant.now())
                .set("cacheRevision", UUID.randomUUID().toString())
                .addToSet("appliedOperationIds", event.getOperationId());
        if (title != null) update.set("encryptedTitle", title).unset("title");
        if (dto.completed() != null) update.set("completed", dto.completed());
        Criteria criteria = Criteria.where("_id").is(event.getId()).and("userId").is(event.getUserId())
                .and("appliedOperationIds").ne(event.getOperationId());
        if (migrateLegacyTitle) criteria.and("cacheRevision").is(existing.getCacheRevision());
        Query query = Query.query(criteria);
        var result = mongoTemplate.updateFirst(query, update, Activity.class);
        if (result.getMatchedCount() == 0) {
            Activity current = activityRepository.findByIdAndUserId(event.getId(), event.getUserId())
                    .orElseThrow(() -> new IllegalStateException("Atividade não encontrada"));
            if (current.getAppliedOperationIds() == null
                    || !current.getAppliedOperationIds().contains(event.getOperationId())) {
                throw new IllegalStateException("Atualização não aplicada");
            }
            return;
        }
        activityCache.invalidateActivity(event.getUserId(), event.getId(), existing.getCacheRevision());
        activityCache.invalidateList(event.getUserId(), previousListRevision);
    }

    /** Valida um título já cifrado ou cifra o texto recebido, vinculando-o à atividade e ao usuário. */
    private String encryptedTitle(ActivityWritePayload payload, String id, String userId) {
        // O evento deve usar uma única representação do título, evitando ambiguidade.
        if (payload.title() != null && payload.encryptedTitle() != null) {
            throw new IllegalArgumentException("Evento contém dois títulos");
        }
        if (payload.encryptedTitle() != null) {
            // A descriptografia autentica o conteúdo e seu vínculo com este ID e usuário.
            titleCipher.decrypt(payload.encryptedTitle(), id, userId);
            return payload.encryptedTitle();
        }
        return titleCipher.encrypt(payload.title(), id, userId);
    }
}
