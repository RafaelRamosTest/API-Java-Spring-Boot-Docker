package com.exemple.activity.service;

import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityOperation;
import com.exemple.activity.repository.ActivityLogRepository;
import com.exemple.activity.repository.ActivityRepository;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "OPERATION_TEST_MONGO_URI", matches = ".+")
class OperationMongoIntegrationTest {
    @Test
    void standaloneMongoGuardsTerminalStateAndPreventsOldUpdateReplay() throws Exception {
        try (MongoClient client = MongoClients.create(System.getenv("OPERATION_TEST_MONGO_URI"))) {
            MongoTemplate mongo = new MongoTemplate(client, "operation_test_" + UUID.randomUUID().toString().replace("-", ""));
            ExecutorService threads = Executors.newFixedThreadPool(2);
            try {
                OperationTrackingService tracking = new OperationTrackingService(mongo);
                String first = tracking.create("user", "activity", ActivityEvent.EventType.UPDATE);
                String second = tracking.create("user", "activity", ActivityEvent.EventType.UPDATE);
                ActivityEvent firstEvent = event(first);
                ActivityEvent secondEvent = event(second);
                Activity item = new Activity();
                item.setId("activity");
                item.setUserId("user");
                item.setCompleted(false);
                item.setTitle("legacy title");
                mongo.insert(item);
                ActivityRepository repo = mock(ActivityRepository.class);
                when(repo.findByIdAndUserId(anyString(), anyString())).thenAnswer(call ->
                        Optional.ofNullable(mongo.findOne(Query.query(Criteria.where("_id").is(call.getArgument(0))
                                .and("userId").is(call.getArgument(1))), Activity.class)));
                var persistence = new ActivityKafkaPersistenceService(mock(ActivityMapper.class),
                        new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32])),
                        repo, mock(ActivityLogRepository.class), mock(ActivityCache.class), mongo);
                persistence.updateActivityKafka(firstEvent, new ActivityWritePayload(null, null, true));
                tracking.uncertain(firstEvent);
                tracking.processingFailed(firstEvent);
                assertEquals(ActivityOperation.Status.PROCESSING_FAILED, tracking.find(first, "user").status());
                tracking.uncertain(firstEvent);
                assertEquals(ActivityOperation.Status.PROCESSING_FAILED, tracking.find(first, "user").status());
                persistence.updateActivityKafka(secondEvent, new ActivityWritePayload(null, null, false));
                persistence.updateActivityKafka(firstEvent, new ActivityWritePayload(null, null, true));
                tracking.verify(firstEvent);
                tracking.complete(firstEvent);
                assertEquals(ActivityOperation.Status.COMPLETED, tracking.find(first, "user").status());
                tracking.processingFailed(firstEvent);
                assertEquals(ActivityOperation.Status.COMPLETED, tracking.find(first, "user").status());
                Activity saved = mongo.findById("activity", Activity.class);
                assertNotNull(saved);
                assertFalse(saved.getCompleted());
                assertNull(saved.getTitle());
                assertNotNull(saved.getEncryptedTitle());
                assertTrue(saved.getAppliedOperationIds().containsAll(java.util.List.of(first, second)));

                CountDownLatch start = new CountDownLatch(1);
                Future<?> completed = threads.submit(() -> { await(start); tracking.complete(secondEvent); });
                Future<?> uncertain = threads.submit(() -> { await(start); tracking.processingFailed(secondEvent); });
                start.countDown();
                completed.get(10, TimeUnit.SECONDS);
                uncertain.get(10, TimeUnit.SECONDS);
                assertEquals(ActivityOperation.Status.COMPLETED, tracking.find(second, "user").status());
            } finally {
                threads.shutdownNow();
                mongo.getDb().drop();
            }
        }
    }

    private static ActivityEvent event(String id) {
        return ActivityEvent.builder().operationId(id).id("activity").userId("user")
                .eventType(ActivityEvent.EventType.UPDATE).build();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
