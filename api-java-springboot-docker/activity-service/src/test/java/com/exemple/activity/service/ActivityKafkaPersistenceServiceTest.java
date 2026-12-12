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
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Testa persistência de eventos Kafka e invalidação de cache com dependências simuladas pelo Mockito. */
class ActivityKafkaPersistenceServiceTest {
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final org.springframework.data.mongodb.core.MongoTemplate mongo = mock(org.springframework.data.mongodb.core.MongoTemplate.class);
    private final ActivityLogRepository logs = mock(ActivityLogRepository.class);
    private final ActivityCache cache = mock(ActivityCache.class);
    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ActivityKafkaPersistenceService service = new ActivityKafkaPersistenceService(
            Mappers.getMapper(ActivityMapper.class), cipher, repository, logs, cache, mongo);

    /** Verifica criação idempotente para o mesmo dono e rejeição de outro dono. */
    @Test
    void duplicateCreateIsIdempotentButForeignOwnerFails() {
        // Um ID existente do mesmo dono é ignorado; outro dono não pode reutilizá-lo.
        Activity activity = activity("id", "user");
        when(repository.findById("id")).thenReturn(Optional.of(activity));

        service.saveActivityKafka(activity("id", "user"), new ActivityWritePayload(null, null, null));
        assertThrows(IllegalStateException.class, () -> service.saveActivityKafka(
                activity("id", "other"), new ActivityWritePayload("title", null, true)));
        verify(repository, never()).insert(any(Activity.class));
        verifyNoInteractions(cache);
    }

    /** Verifica que falha na inserção não invalida a lista em cache. */
    @Test
    void insertFailureDoesNotInvalidateCache() {
        // Captura a revisão antiga, mas simula falha na inserção antes da invalidação.
        Activity activity = activity("id", "user");
        when(repository.findById("id")).thenReturn(Optional.empty());
        when(cache.listRevisionBeforeWrite("user")).thenReturn("old-list");
        when(repository.insert(activity)).thenThrow(new DataAccessResourceFailureException("offline"));

        assertThrows(DataAccessResourceFailureException.class,
                () -> service.saveActivityKafka(activity, new ActivityWritePayload("title", null, true)));
        verify(cache, never()).invalidateList(anyString(), any());
    }

    /** Verifica criptografia e invalidação das revisões antigas somente após salvar. */
    @Test
    void updateUsesOldRevisionsAndInvalidatesOnlyAfterSaving() {
        // Prepara revisões anteriores para conferir os argumentos usados na limpeza.
        Activity activity = activity("id", "user");
        activity.setCacheRevision("old-item");
        when(repository.findByIdAndUserId("id", "user")).thenReturn(Optional.of(activity));
        when(cache.listRevisionBeforeWrite("user")).thenReturn("old-list");
        when(mongo.updateFirst(any(), any(), eq(Activity.class))).thenReturn(com.mongodb.client.result.UpdateResult.acknowledged(1, 1L, null));

        service.updateActivityKafka(ActivityEvent.builder().id("id").userId("user").build(),
                new ActivityWritePayload("title", null, true));

        // Confere a cifra e usa inOrder para provar que salvar antecede as invalidações.
        assertNull(activity.getTitle());
        assertEquals("title", cipher.decrypt(activity.getEncryptedTitle(), "id", "user"));
        assertNotNull(activity.getCacheRevision());
        assertNotEquals("old-item", activity.getCacheRevision());
        var order = inOrder(repository, mongo, cache);
        order.verify(cache).listRevisionBeforeWrite("user");
        order.verify(mongo).updateFirst(any(), any(), eq(Activity.class));
        order.verify(cache).invalidateActivity("user", "id", "old-item");
        order.verify(cache).invalidateList("user", "old-list");
    }

    /** Verifica propagação de falhas de atualização e auditoria sem invalidar o cache. */
    @Test
    void updateAndAuditFailuresPropagateWithoutCacheInvalidation() {
        // Uma falha ao salvar atividade deve propagar sem remover entradas do cache.
        Activity activity = activity("id", "user");
        when(repository.findByIdAndUserId("id", "user")).thenReturn(Optional.of(activity));
        when(mongo.updateFirst(any(), any(), eq(Activity.class))).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.updateActivityKafka(
                ActivityEvent.builder().id("id").userId("user").build(),
                new ActivityWritePayload("title", null, true)));
        verify(cache, never()).invalidateActivity(anyString(), anyString(), any());
        verify(cache, never()).invalidateList(anyString(), any());

        // A persistência de auditoria também deve propagar a falha do repositório.
        ActivityLog log = new ActivityLog();
        when(logs.save(log)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.saveLogKafka(log));
    }

    /** Cria uma atividade mínima com ID e proprietário para os testes. */
    private Activity activity(String id, String userId) {
        Activity activity = new Activity();
        activity.setId(id);
        activity.setUserId(userId);
        return activity;
    }
}
