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

class ActivityKafkaPersistenceServiceTest {
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final ActivityLogRepository logs = mock(ActivityLogRepository.class);
    private final ActivityCache cache = mock(ActivityCache.class);
    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ActivityKafkaPersistenceService service = new ActivityKafkaPersistenceService(
            Mappers.getMapper(ActivityMapper.class), cipher, repository, logs, cache);

    @Test
    void duplicateCreateIsIdempotentButForeignOwnerFails() {
        Activity activity = activity("id", "user");
        when(repository.findById("id")).thenReturn(Optional.of(activity));

        service.saveActivityKafka(activity("id", "user"), new ActivityWritePayload(null, null, null));
        assertThrows(IllegalStateException.class, () -> service.saveActivityKafka(
                activity("id", "other"), new ActivityWritePayload("title", null, true)));
        verify(repository, never()).insert(any(Activity.class));
        verifyNoInteractions(cache);
    }

    @Test
    void insertFailureDoesNotInvalidateCache() {
        Activity activity = activity("id", "user");
        when(repository.findById("id")).thenReturn(Optional.empty());
        when(cache.listRevisionBeforeWrite("user")).thenReturn("old-list");
        when(repository.insert(activity)).thenThrow(new DataAccessResourceFailureException("offline"));

        assertThrows(DataAccessResourceFailureException.class,
                () -> service.saveActivityKafka(activity, new ActivityWritePayload("title", null, true)));
        verify(cache, never()).invalidateList(anyString(), any());
    }

    @Test
    void updateUsesOldRevisionsAndInvalidatesOnlyAfterSaving() {
        Activity activity = activity("id", "user");
        activity.setCacheRevision("old-item");
        when(repository.findByIdAndUserId("id", "user")).thenReturn(Optional.of(activity));
        when(cache.listRevisionBeforeWrite("user")).thenReturn("old-list");

        service.updateActivityKafka(ActivityEvent.builder().id("id").userId("user").build(),
                new ActivityWritePayload("title", null, true));

        assertNull(activity.getTitle());
        assertEquals("title", cipher.decrypt(activity.getEncryptedTitle(), "id", "user"));
        assertNotNull(activity.getCacheRevision());
        assertNotEquals("old-item", activity.getCacheRevision());
        var order = inOrder(repository, cache);
        order.verify(cache).listRevisionBeforeWrite("user");
        order.verify(repository).save(activity);
        order.verify(cache).invalidateActivity("user", "id", "old-item");
        order.verify(cache).invalidateList("user", "old-list");
    }

    @Test
    void updateAndAuditFailuresPropagateWithoutCacheInvalidation() {
        Activity activity = activity("id", "user");
        when(repository.findByIdAndUserId("id", "user")).thenReturn(Optional.of(activity));
        when(repository.save(activity)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.updateActivityKafka(
                ActivityEvent.builder().id("id").userId("user").build(),
                new ActivityWritePayload("title", null, true)));
        verify(cache, never()).invalidateActivity(anyString(), anyString(), any());
        verify(cache, never()).invalidateList(anyString(), any());

        ActivityLog log = new ActivityLog();
        when(logs.save(log)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.saveLogKafka(log));
    }

    private Activity activity(String id, String userId) {
        Activity activity = new Activity();
        activity.setId(id);
        activity.setUserId(userId);
        return activity;
    }
}
