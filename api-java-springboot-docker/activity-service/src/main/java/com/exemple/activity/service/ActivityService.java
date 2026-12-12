package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.*;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.DuplicateActivityTitleException;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.exception.KafkaConfirmationException;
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

import java.text.Normalizer;
import java.util.List;
import java.util.Objects;

/** Orquestra consultas e solicitações de escrita de atividades, incluindo cache e auditoria. */
@Service
@RequiredArgsConstructor // 👈 Gera o construtor automaticamente para todos os campos final
public class ActivityService {

    private static final Logger logger = LoggerFactory.getLogger(ActivityService.class);
    private static final int PAGE_SIZE = 10;
    private static final int TITLE_SCAN_BATCH_SIZE = 100;
    private final ActivityMapper activityMapper;
    private final ActivityTitleCipher titleCipher;
    private final AuditLogPublisher auditLogPublisher;
    private final ActivityEventPublisher activityEventPublisher;

    private final ActivityRepository activityRepository;
    private final ActivityCache activityCache;
    private final ExternalActivityClient externalActivityClient;
    private final OperationTrackingService operationTrackingService;

    // --- FLUXO DO GET ---
    /** Consulta a fonte externa diretamente e publica auditoria da leitura. */
    public List<ActivityResponseExternal> listAllActivitiesExternal(String userId, String route) {
        // Consulta a API externa sem Redis; o circuito pode impedir chamadas durante falhas.
        List<ActivityResponseExternal> activities = externalActivityClient.listActivities();

        // Registra quem consultou, a rota e a quantidade retornada, sem incluir os dados das atividades.
        auditLogPublisher.publishSuccess(userId, route, activities.size(), null);
        // O log estruturado permite identificar a operação e a quantidade de resultados.
        logger.atInfo().addKeyValue("operation", "list_external_activities")
                .addKeyValue("total", activities.size()).log("Activities retrieved");
        return activities;
    }

    /** Consulta uma página de atividades do usuário, usando cache e auditando o resultado. */
    public ActivityListResponse listAllActivitiesInternal(String userId, String route, int page) {
        // As páginas começam em zero; índices negativos não são aceitos.
        if (page < 0) {
            throw new IllegalArgumentException("page must not be negative");
        }

        // O cache confere a revisão da lista no MongoDB. Em caso de ausência no Redis,
        // executa a função informada para buscar até 10 registros do usuário no banco.
        // O ID desempata atividades com a mesma data, mantendo a ordenação estável.
        var cachedPage = activityCache.internalPage(userId, page, PAGE_SIZE, () ->
                activityRepository.findAllByUserId(userId, PageRequest.of(page, PAGE_SIZE,
                        Sort.by(Sort.Order.desc("timestamp"), Sort.Order.desc("id")))));

        // Converte as entidades em DTOs de resposta e descriptografa os títulos quando necessário.
        List<ActivityResponseInternal> responseList = cachedPage.activities().stream()
                .map(this::toInternalResponse).toList();
        // A auditoria também é publicada quando os dados vêm do cache.
        auditLogPublisher.publishSuccess(userId, route, responseList.size(), null);
        logger.atInfo().addKeyValue("operation", "list_internal_activities")
                .addKeyValue("total", responseList.size()).log("Activities retrieved");

        // Calcula o total de páginas arredondando para cima e inclui os metadados na resposta.
        long total = cachedPage.totalElements();
        return new ActivityListResponse(responseList.size(), responseList, page, PAGE_SIZE,
                (int) ((total + PAGE_SIZE - 1) / PAGE_SIZE), total);
    }

    /** Busca uma atividade do usuário pelo ID, com cache e auditoria da leitura. */
    public ActivityResponseInternal getActivityById(String id, String userId, String route) {
        // O cache verifica a revisão do item; se necessário, busca no MongoDB pelo ID e usuário.
        // Se a atividade não existir para esse usuário, lança a exceção tratada como HTTP 404.
        Activity activity = activityCache.internal(userId, "id", id, () -> List.of(
                activityRepository.findByIdAndUserId(id, userId)
                        .orElseThrow(ResourceNotFoundException::new))).get(0);

        // Converte a entidade e registra a leitura, inclusive em acertos do cache.
        ActivityResponseInternal response = toInternalResponse(activity);
        auditLogPublisher.publishSuccess(userId, route, 1, id);
        return response;
    }

    // --- FLUXO DO POST ---
    /** Gera um ID e publica a criação no Kafka; a persistência ocorre no consumidor. */
    public ActivityOperationResponse createActivity(ActivityCreateRequest activity, String userId, String route) {
        ensureTitleAvailable(activity.title(), null);
        // Gera no servidor um novo ID TSID e preserva os demais dados da solicitação.
        activity = new ActivityCreateRequest(
                String.valueOf(io.hypersistence.tsid.TSID.fast().toLong()),
                activity.title(),
                activity.completed()
        );
        // A variável é usada também pela função de auditoria passada abaixo.
        ActivityCreateRequest createdActivity = activity;
        String operationId = operationTrackingService.create(userId, createdActivity.id(), ActivityEvent.EventType.CREATE);
        ActivityEvent trackingEvent = ActivityEvent.builder().id(createdActivity.id()).userId(userId)
                .eventType(ActivityEvent.EventType.CREATE).operationId(operationId).build();

        try {
            // Publica o evento e aguarda a confirmação do Kafka; o consumidor persistirá depois.
            activityEventPublisher.publishCreate(userId, createdActivity, operationId);
        } catch (DependencyUnavailableException e) {
            markUncertain(trackingEvent);
            throw new KafkaConfirmationException(operationId, createdActivity.id(), e);
        }

        // Registra que a criação foi aceita, não que já foi persistida no MongoDB.
        publishAcceptedAudit(() -> auditLogPublisher.publishAcceptedLogCreate(userId, route, createdActivity.id()));
        logger.atInfo().addKeyValue("operation", "create").addKeyValue("operationId", operationId)
                .log("Activity event confirmed");
        return new ActivityOperationResponse(createdActivity.id(),
                "Cadastro em andamento. Em alguns instantes será concluído e poderá consultar", operationId);
    }

    // --- FLUXO DO PUT ---
    /** Confirma a existência da atividade e publica sua atualização para processamento assíncrono. */
    public ActivityOperationResponse updateActivity(String id, ActivityUpdateRequest request, String userId, String route) {
        // A busca por ID e usuário impede atualizar atividades de outro proprietário.
        activityRepository.findByIdAndUserId(id, userId)
                .orElseThrow(ResourceNotFoundException::new);

        if (request.getTitle() != null) {
            ensureTitleAvailable(request.getTitle(), id);
        }

        // Confirma a publicação no Kafka; a atualização no MongoDB ocorre no consumidor.
        String operationId = operationTrackingService.create(userId, id, ActivityEvent.EventType.UPDATE);
        ActivityEvent trackingEvent = ActivityEvent.builder().id(id).userId(userId)
                .eventType(ActivityEvent.EventType.UPDATE).operationId(operationId).build();
        try {
            activityEventPublisher.publishUpdate(userId, id, request, operationId);
        } catch (DependencyUnavailableException e) {
            markUncertain(trackingEvent);
            throw new KafkaConfirmationException(operationId, id, e);
        }

        // Registra a aceitação da operação sem afirmar que a atualização já foi persistida.
        publishAcceptedAudit(() -> auditLogPublisher.publishAcceptedLogUpdate(userId, route, id));
        logger.atInfo().addKeyValue("operation", "update").addKeyValue("operationId", operationId)
                .log("Activity event confirmed");
        return new ActivityOperationResponse(id,
                "Atualização em andamento. Em alguns instantes será concluído e poderá consultar", operationId);
    }

    private void markUncertain(ActivityEvent event) {
        try {
            operationTrackingService.uncertain(event);
        } catch (RuntimeException e) {
            logger.atError().addKeyValue("operationId", event.getOperationId()).setCause(e)
                    .log("Could not mark uncertain; persisted pending status requires reconciliation");
        }
    }

    /** Compara o título com os documentos persistidos, sem distinguir maiúsculas de minúsculas. */
    private void ensureTitleAvailable(String title, String excludedId) {
        String normalized = Normalizer.normalize(title, Normalizer.Form.NFC);
        var page = PageRequest.of(0, TITLE_SCAN_BATCH_SIZE, Sort.by("id"));
        List<Activity> candidates = activityRepository.findTitleCandidates(page);
        while (!candidates.isEmpty()) {
            for (Activity candidate : candidates) {
                if (Objects.equals(candidate.getId(), excludedId)) {
                    continue;
                }
                String existingTitle = candidate.getEncryptedTitle() != null
                        ? titleCipher.decrypt(candidate.getEncryptedTitle(), candidate.getId(), candidate.getUserId())
                        : candidate.getTitle();
                if (existingTitle != null
                        && Normalizer.normalize(existingTitle, Normalizer.Form.NFC).equalsIgnoreCase(normalized)) {
                    throw new DuplicateActivityTitleException();
                }
            }
            if (candidates.size() < TITLE_SCAN_BATCH_SIZE) {
                break;
            }
            candidates = activityRepository.findTitleCandidatesAfter(candidates.get(candidates.size() - 1).getId(), page);
        }
    }

    /** Tenta publicar a auditoria sem desfazer um evento de atividade já confirmado. */
    private void publishAcceptedAudit(Runnable auditAction) {
        try {
            // Executa a ação de auditoria recebida para criação ou atualização.
            auditAction.run();
        } catch (RuntimeException e) {
            // Não troca a resposta da operação já aceita por uma falha de auditoria.
            logger.atError().addKeyValue("errorType", e.getClass().getName())
                    .log("Activity event confirmed but audit publication failed");
        }
    }

    /** Converte a entidade para resposta e descriptografa o título quando armazenado cifrado. */
    private ActivityResponseInternal toInternalResponse(Activity activity) {
        // O MapStruct copia os campos da entidade para o DTO enviado ao cliente.
        ActivityResponseInternal response = activityMapper.toActivityResponseInternal(activity);
        // Quando existe título cifrado, usa o ID e o usuário para autenticá-lo e descriptografá-lo.
        if (activity.getEncryptedTitle() != null) {
            response.setTitle(titleCipher.decrypt(activity.getEncryptedTitle(), activity.getId(), activity.getUserId()));
        }
        return response;
    }
}