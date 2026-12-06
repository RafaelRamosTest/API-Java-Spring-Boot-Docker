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
            if (activity.getUserId().equals(existingActivity.get().getUserId())) {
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
        activityRepository.save(existingActivity);
        activityCache.invalidateActivity(event.getUserId(), event.getId(), previousRevision);
        activityCache.invalidateList(event.getUserId(), previousListRevision);

        logger.atInfo().addKeyValue("operation", "update").log("Activity persisted");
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
