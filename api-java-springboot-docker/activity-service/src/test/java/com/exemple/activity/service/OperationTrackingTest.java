package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.consumer.ActivityConsumer;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.*;
import com.exemple.activity.exception.*;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityOperation;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.repository.ActivityLogRepository;
import com.exemple.activity.repository.ActivityRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.result.UpdateResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationTrackingTest {
    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final OperationTrackingService tracking = new OperationTrackingService(mongo);

    @Test
    void createsDistinctRecordsBeforePublishingAndKeepsOwnership() {
        String first = tracking.create("user", "activity", ActivityEvent.EventType.UPDATE);
        String second = tracking.create("user", "activity", ActivityEvent.EventType.UPDATE);
        assertNotEquals(first, second);
        ArgumentCaptor<ActivityOperation> records = ArgumentCaptor.forClass(ActivityOperation.class);
        verify(mongo, times(2)).insert(records.capture());
        assertEquals(ActivityOperation.Status.PENDING, records.getValue().status());
        assertEquals("user", records.getValue().userId());
        assertEquals("activity", records.getValue().activityId());
        assertThrows(ResourceNotFoundException.class, () -> tracking.find(first, "other"));
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findOne(query.capture(), eq(ActivityOperation.class));
        assertEquals("other", query.getValue().getQueryObject().get("userId"));
    }

    @Test
    void transitionUsesAtomicGuardAndDoesNotOverwriteTerminalStatus() {
        ActivityEvent event = event();
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(ActivityOperation.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null));
        when(mongo.findOne(any(Query.class), eq(ActivityOperation.class))).thenReturn(
                new ActivityOperation("op", "user", "activity", "UPDATE",
                        ActivityOperation.Status.COMPLETED, Instant.now(), Instant.now()));
        tracking.uncertain(event);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(ActivityOperation.class));
        assertTrue(query.getValue().getQueryObject().toString().contains("PENDING"));
        assertTrue(query.getValue().getQueryObject().toString().contains("UNCERTAIN"));
        assertEquals("activity", query.getValue().getQueryObject().get("activityId"));
        assertEquals(ActivityOperation.Status.UNCERTAIN,
                ((org.bson.Document) update.getValue().getUpdateObject().get("$set")).get("status"));
    }

    @Test
    void processingFailureIsNotDowngradedByUncertainAndCanBeCompleted() {
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(ActivityOperation.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        when(mongo.findOne(any(Query.class), eq(ActivityOperation.class))).thenReturn(
                new ActivityOperation("op", "user", "activity", "UPDATE",
                        ActivityOperation.Status.PROCESSING_FAILED, Instant.now(), Instant.now()));
        tracking.uncertain(event());
        tracking.complete(event());
        ArgumentCaptor<Query> queries = ArgumentCaptor.forClass(Query.class);
        verify(mongo, times(2)).updateFirst(queries.capture(), any(Update.class), eq(ActivityOperation.class));
        assertFalse(queries.getAllValues().get(0).getQueryObject().toString().contains("PROCESSING_FAILED"));
        assertTrue(queries.getAllValues().get(1).getQueryObject().toString().contains("PROCESSING_FAILED"));
    }

    @Test
    void dltTransitionPreservesCompletedAndRejectsMismatchedOperation() {
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(ActivityOperation.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null));
        when(mongo.findOne(any(Query.class), eq(ActivityOperation.class))).thenReturn(
                new ActivityOperation("op", "user", "activity", "UPDATE",
                        ActivityOperation.Status.COMPLETED, Instant.now(), Instant.now()),
                new ActivityOperation("op", "user", "other", "UPDATE",
                        ActivityOperation.Status.COMPLETED, Instant.now(), Instant.now()));
        tracking.processingFailed(event());
        assertThrows(IllegalStateException.class, () -> tracking.processingFailed(event()));
        ArgumentCaptor<Update> updates = ArgumentCaptor.forClass(Update.class);
        verify(mongo, times(2)).updateFirst(any(Query.class), updates.capture(), eq(ActivityOperation.class));
        assertEquals(ActivityOperation.Status.PROCESSING_FAILED,
                ((org.bson.Document) updates.getValue().getUpdateObject().get("$set")).get("status"));
    }

    @Test
    void updateDeduplicationIsPartOfAtomicActivityWrite() {
        ActivityRepository repo = mock(ActivityRepository.class);
        ActivityCache cache = mock(ActivityCache.class);
        ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
        var persistence = new ActivityKafkaPersistenceService(mock(ActivityMapper.class), cipher, repo,
                mock(ActivityLogRepository.class), cache, mongo);
        Activity activity = new Activity();
        activity.setId("activity"); activity.setUserId("user");
        when(repo.findByIdAndUserId("activity", "user")).thenReturn(Optional.of(activity));
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(Activity.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        persistence.updateActivityKafka(event(), new ActivityWritePayload(null, null, true));
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(query.capture(), update.capture(), eq(Activity.class));
        assertTrue(query.getValue().getQueryObject().toJson().contains("appliedOperationIds"));
        assertEquals("op", ((org.bson.Document) update.getValue().getUpdateObject().get("$addToSet"))
                .get("appliedOperationIds"));
        activity.setAppliedOperationIds(List.of("op"));
        persistence.updateActivityKafka(event(), new ActivityWritePayload(null, null, false));
        verify(mongo, times(1)).updateFirst(any(Query.class), any(Update.class), eq(Activity.class));
    }

    @Test
    void consumerRetriesWhenStatusPersistenceFailsAndDoesNotClaimFailure() {
        OperationTrackingService status = mock(OperationTrackingService.class);
        ActivityKafkaPersistenceService persistence = mock(ActivityKafkaPersistenceService.class);
        ActivityConsumer consumer = new ActivityConsumer(new ObjectMapper(), persistence,
                mock(ActivityMapper.class), status);
        doThrow(new IllegalStateException("mongo unavailable")).when(status).complete(any());
        String message = "{\"eventType\":\"UPDATE\",\"id\":\"activity\",\"userId\":\"user\","
                + "\"operationId\":\"op\",\"payload\":{\"completed\":true}}";
        assertThrows(IllegalStateException.class, () -> consumer.consumeActivities(message));
        verify(persistence).updateActivityKafka(any(), any());
        verify(status).uncertain(any());
    }

    @Test
    void kafkaTimeoutReturnsTrackedIdEvenWhenStatusWriteFails() {
        OperationTrackingService status = mock(OperationTrackingService.class);
        ActivityEventPublisher publisher = mock(ActivityEventPublisher.class);
        ActivityRepository repo = mock(ActivityRepository.class);
        when(status.create("user", "activity", ActivityEvent.EventType.UPDATE)).thenReturn("op");
        when(repo.findByIdAndUserId("activity", "user")).thenReturn(Optional.of(new Activity()));
        doThrow(new DependencyUnavailableException("timeout", new RuntimeException())).when(publisher)
                .publishUpdate(anyString(), anyString(), any(), anyString());
        doThrow(new IllegalStateException("mongo down")).when(status).uncertain(any());
        var service = new ActivityService(mock(ActivityMapper.class), mock(ActivityTitleCipher.class),
                mock(AuditLogPublisher.class), publisher, repo, mock(ActivityCache.class),
                mock(ExternalActivityClient.class), status);
        KafkaConfirmationException ex = assertThrows(KafkaConfirmationException.class,
                () -> service.updateActivity("activity", new ActivityUpdateRequest(null, true), "user", "PUT"));
        assertEquals("op", ex.getOperationId());
        var order = inOrder(status, publisher);
        order.verify(status).create("user", "activity", ActivityEvent.EventType.UPDATE);
        order.verify(publisher).publishUpdate(eq("user"), eq("activity"), any(), eq("op"));
    }

    @Test
    void trackingFailurePreventsPublicationAndConfirmedUpdateReturnsItsOperationId() {
        OperationTrackingService status = mock(OperationTrackingService.class);
        ActivityEventPublisher publisher = mock(ActivityEventPublisher.class);
        ActivityRepository repo = mock(ActivityRepository.class);
        when(repo.findByIdAndUserId("activity", "user")).thenReturn(Optional.of(new Activity()));
        when(status.create("user", "activity", ActivityEvent.EventType.UPDATE))
                .thenThrow(new IllegalStateException("mongo unavailable")).thenReturn("op");
        var service = new ActivityService(mock(ActivityMapper.class), mock(ActivityTitleCipher.class),
                mock(AuditLogPublisher.class), publisher, repo, mock(ActivityCache.class),
                mock(ExternalActivityClient.class), status);
        var request = new ActivityUpdateRequest(null, true);
        assertThrows(IllegalStateException.class,
                () -> service.updateActivity("activity", request, "user", "PUT"));
        verifyNoInteractions(publisher);
        ActivityOperationResponse response = service.updateActivity("activity", request, "user", "PUT");
        assertEquals("activity", response.id());
        assertEquals("op", response.operationId());
        verify(publisher).publishUpdate("user", "activity", request, "op");
    }

    private ActivityEvent event() {
        return ActivityEvent.builder().operationId("op").id("activity").userId("user")
                .eventType(ActivityEvent.EventType.UPDATE).build();
    }
}
