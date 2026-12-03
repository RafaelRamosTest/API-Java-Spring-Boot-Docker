package com.exemple.activity.cache;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.repository.ActivityLogRepository;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.service.ActivityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ActivityCacheTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final Map<String, String> stored = new ConcurrentHashMap<>();
    private final List<Activity> documents = new ArrayList<>();
    private final AtomicBoolean redisUnavailable = new AtomicBoolean();
    private final ActivityCache cache = new ActivityCache(redis, json, repository, cipher);
    private Activity aliceActivity;

    @BeforeEach
    void setup() {
        stored.clear();
        documents.clear();
        aliceActivity = activity("a", "alice", "rev-a", "private title");
        documents.add(aliceActivity);

        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(invocation -> {
            if (redisUnavailable.get()) {
                throw new DataAccessResourceFailureException("redis offline");
            }
            return stored.get(invocation.getArgument(0));
        });
        doAnswer(invocation -> {
            if (redisUnavailable.get()) {
                throw new DataAccessResourceFailureException("redis offline");
            }
            stored.put(invocation.getArgument(0), invocation.getArgument(1));
            assertEquals(Duration.ofHours(24), invocation.getArgument(2));
            return null;
        }).when(values).set(anyString(), anyString(), any(Duration.class));
        when(redis.delete(anyString())).thenAnswer(invocation -> {
            if (redisUnavailable.get()) {
                throw new DataAccessResourceFailureException("redis offline");
            }
            return stored.remove(invocation.getArgument(0)) != null;
        });
        when(repository.findCacheRevisionsByUserId(anyString(), any(Sort.class))).thenAnswer(invocation -> {
            String user = invocation.getArgument(0);
            return documents.stream().filter(item -> user.equals(item.getUserId())).toList();
        });
        when(repository.findCacheRevisionByIdAndUserId(anyString(), anyString())).thenAnswer(invocation ->
                documents.stream()
                        .filter(item -> invocation.getArgument(0).equals(item.getId()))
                        .filter(item -> invocation.getArgument(1).equals(item.getUserId()))
                        .findFirst());
        when(repository.findByIdAndUserId(anyString(), anyString())).thenAnswer(invocation ->
                documents.stream()
                        .filter(item -> invocation.getArgument(0).equals(item.getId()))
                        .filter(item -> invocation.getArgument(1).equals(item.getUserId()))
                        .findFirst());
        when(repository.findById(anyString())).thenAnswer(invocation -> documents.stream()
                .filter(item -> invocation.getArgument(0).equals(item.getId())).findFirst());
        when(repository.findAllByUserId(anyString(), any(Sort.class))).thenAnswer(invocation -> documents.stream()
                .filter(item -> invocation.getArgument(0).equals(item.getUserId())).toList());
        doAnswer(invocation -> {
            Activity activity = invocation.getArgument(0);
            documents.add(activity);
            return activity;
        }).when(repository).insert(any(Activity.class));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(Activity.class));
    }

    @Test
    void internalCacheEncryptsTitlesAndSeparatesUsers() {
        AtomicInteger sourceCalls = new AtomicInteger();
        List<Activity> first = cache.internal("alice", "all", "", () -> {
            sourceCalls.incrementAndGet();
            return List.of(aliceActivity);
        });
        assertEquals("private title", first.get(0).getTitle());

        Activity hit = cache.internal("alice", "all", "", () -> fail("expected cache hit")).get(0);
        assertNull(hit.getTitle());
        assertEquals("private title", cipher.decrypt(hit.getEncryptedTitle(), "a", "alice"));
        assertEquals(1, sourceCalls.get());
        assertTrue(stored.values().stream().noneMatch(value -> value.contains("private title")));

        when(repository.findCacheRevisionsByUserId(eq("bob"), any(Sort.class))).thenReturn(List.of());
        assertTrue(cache.internal("bob", "all", "", List::of).isEmpty());
        assertEquals(2, stored.size());
    }

    @Test
    void updateDeletesOldItemAndListButPreservesOtherItemsAndUsers() {
        Activity anotherAliceActivity = activity("b", "alice", "rev-b", "other title");
        Activity bobActivity = activity("c", "bob", "rev-c", "bob title");
        documents.add(anotherAliceActivity);
        documents.add(bobActivity);

        cache.internal("alice", "id", "a", () -> List.of(aliceActivity));
        cache.internal("alice", "id", "b", () -> List.of(anotherAliceActivity));
        cache.internal("bob", "id", "c", () -> List.of(bobActivity));
        cache.internal("alice", "all", "", () -> List.of(aliceActivity, anotherAliceActivity));
        cache.external("alice", () -> List.of(new ActivityResponseExternal("1", "external", "today", true)));

        String oldItemKey = itemKeyFor("a");
        String oldListKey = stored.keySet().stream().filter(key -> key.contains(":list:")).findFirst().orElseThrow();
        String aliceExternalKey = stored.keySet().stream().filter(key -> key.endsWith(":external")).findFirst().orElseThrow();
        String otherItemKey = itemKeyFor("b");
        String bobItemKey = itemKeyFor("c");

        ActivityService service = service();
        service.updateActivityKafka(updateEvent("a", "alice"), new ActivityWritePayload("new title", null, true));

        assertFalse(stored.containsKey(oldItemKey));
        assertTrue(stored.containsKey(otherItemKey));
        assertTrue(stored.containsKey(bobItemKey));
        assertFalse(stored.containsKey(oldListKey));
        assertTrue(stored.containsKey(aliceExternalKey));
        verify(redis).delete(oldItemKey);
        verify(redis).delete(oldListKey);
        verify(redis, times(2)).delete(anyString());
        var persistenceThenCleanup = inOrder(repository, redis);
        persistenceThenCleanup.verify(repository).save(aliceActivity);
        persistenceThenCleanup.verify(redis).delete(oldItemKey);
        persistenceThenCleanup.verify(redis).delete(oldListKey);

        Activity updated = cache.internal("alice", "id", "a", () -> List.of(aliceActivity)).get(0);
        assertEquals("new title", cipher.decrypt(updated.getEncryptedTitle(), "a", "alice"));
    }

    @Test
    void createDeletesOldListButPreservesExistingItemAndExternalKeys() {
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        cache.internal("alice", "id", "a", () -> List.of(aliceActivity));
        cache.external("alice", () -> List.of(new ActivityResponseExternal("1", "external", "today", true)));
        int previousKeyCount = stored.size();
        String oldListKey = stored.keySet().stream().filter(key -> key.contains(":list:")).findFirst().orElseThrow();
        String oldItemKey = itemKeyFor("a");

        Activity created = activity("new", "alice", null, null);
        ActivityService service = service();
        service.saveActivityKafka(created, new ActivityWritePayload("created", null, true));

        verify(redis).delete(oldListKey);
        verify(redis, times(1)).delete(anyString());
        assertFalse(stored.containsKey(oldListKey));
        assertTrue(stored.containsKey(oldItemKey));
        assertEquals(previousKeyCount - 1, stored.size());
        assertNotNull(created.getCacheRevision());

        List<Activity> freshList = cache.internal("alice", "all", "", () -> List.copyOf(documents));
        assertEquals(2, freshList.size());
        assertEquals(previousKeyCount, stored.size());
        assertEquals("external", cache.external("alice", List::of).get(0).getTitle());
    }

    @Test
    void missingOrForeignItemReturns404WithoutReadingRedisOrReturningCachedData() {
        assertThrows(ResourceNotFoundException.class, () ->
                cache.internal("alice", "id", "missing", List::of));
        assertThrows(ResourceNotFoundException.class, () ->
                cache.internal("bob", "id", "a", List::of));
        verifyNoInteractions(redis);
    }

    @Test
    void legacyMongoItemWithoutRevisionRemainsReadableUntilItsFirstUpdate() {
        aliceActivity.setCacheRevision(null);
        assertEquals("private title",
                cache.internal("alice", "id", "a", () -> List.of(aliceActivity)).get(0).getTitle());
        assertEquals("private title", cipher.decrypt(
                cache.internal("alice", "id", "a", () -> fail("expected cache hit")).get(0).getEncryptedTitle(),
                "a", "alice"));
    }

    @Test
    void concurrentListReadRetriesAgainstTheNewCollectiveRevision() {
        AtomicInteger sourceCalls = new AtomicInteger();
        List<Activity> result = cache.internal("alice", "all", "", () -> {
            if (sourceCalls.incrementAndGet() == 1) {
                aliceActivity.setTitle("new title");
                aliceActivity.setCacheRevision("new-revision");
                return List.of(activity("a", "alice", "rev-a", "stale"));
            }
            return List.of(aliceActivity);
        });

        assertEquals(2, sourceCalls.get());
        assertEquals("new title", result.get(0).getTitle());
        assertEquals(1, stored.size());
    }

    @Test
    void listWrittenAfterConcurrentUpdateIsRemovedAndRetried() {
        AtomicBoolean firstWrite = new AtomicBoolean(true);
        doAnswer(invocation -> {
            stored.put(invocation.getArgument(0), invocation.getArgument(1));
            if (firstWrite.getAndSet(false)) {
                aliceActivity.setCacheRevision("new-revision");
                aliceActivity.setTitle("new title");
            }
            return null;
        }).when(values).set(anyString(), anyString(), any(Duration.class));

        assertEquals("new title", cache.internal("alice", "all", "", () -> List.of(aliceActivity))
                .get(0).getTitle());
        verify(redis, times(1)).delete(anyString());
        assertEquals(1, stored.size());
    }

    @Test
    void cleanupFailureDoesNotFailWriteAndOldListIsNotUsed() {
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        redisUnavailable.set(true);
        service().updateActivityKafka(updateEvent("a", "alice"),
                new ActivityWritePayload("new title", null, true));
        redisUnavailable.set(false);

        Activity updated = cache.internal("alice", "all", "", () -> List.of(aliceActivity)).get(0);
        assertEquals("new title", cipher.decrypt(updated.getEncryptedTitle(), "a", "alice"));
        assertEquals(2, stored.size());
    }

    @Test
    void failedMongoWriteKeepsOldList() {
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        when(repository.save(any(Activity.class))).thenThrow(new DataAccessResourceFailureException("mongo offline"));
        assertThrows(DataAccessResourceFailureException.class, () ->
                service().updateActivityKafka(updateEvent("a", "alice"),
                        new ActivityWritePayload("new title", null, true)));
        verify(redis, never()).delete(anyString());
        assertEquals(1, stored.size());
    }

    @Test
    void revisionCaptureFailureDoesNotPreventCreateOrUpdate() {
        when(repository.findCacheRevisionsByUserId(eq("alice"), any(Sort.class)))
                .thenThrow(new DataAccessResourceFailureException("revision unavailable"));
        Activity created = activity("new", "alice", null, null);
        service().saveActivityKafka(created, new ActivityWritePayload("created", null, true));
        service().updateActivityKafka(updateEvent("a", "alice"),
                new ActivityWritePayload("updated", null, true));
        verify(repository).insert(created);
        verify(repository).save(aliceActivity);
        verify(redis, times(1)).delete(anyString());
    }

    @Test
    void failedInsertKeepsOldList() {
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        when(repository.insert(any(Activity.class))).thenThrow(new DataAccessResourceFailureException("mongo offline"));
        Activity created = activity("new", "alice", null, null);
        assertThrows(DataAccessResourceFailureException.class,
                () -> service().saveActivityKafka(created, new ActivityWritePayload("created", null, true)));
        verify(redis, never()).delete(anyString());
        assertEquals(1, stored.size());
    }

    @Test
    void concurrentItemReadRetriesUsingThePersistedItemRevision() {
        AtomicInteger sourceCalls = new AtomicInteger();
        List<Activity> result = cache.internal("alice", "id", "a", () -> {
            if (sourceCalls.incrementAndGet() == 1) {
                aliceActivity.setCacheRevision("updated-revision");
                aliceActivity.setTitle("updated title");
                return List.of(activity("a", "alice", "rev-a", "stale"));
            }
            return List.of(aliceActivity);
        });

        assertEquals(2, sourceCalls.get());
        assertEquals("updated title", result.get(0).getTitle());
        assertEquals(1, stored.size());
    }

    @Test
    void repeatedRevisionChangesFailRatherThanReturnAnUnverifiedSnapshot() {
        assertThrows(DependencyUnavailableException.class, () -> cache.internal("alice", "all", "", () -> {
            aliceActivity.setCacheRevision("revision-" + System.nanoTime());
            return List.of(aliceActivity);
        }));
    }

    @Test
    void redisOutageFallsBackToMongoButMongoRevisionOutageDoesNotServeCache() {
        redisUnavailable.set(true);
        assertEquals("private title",
                cache.internal("alice", "all", "", () -> List.of(aliceActivity)).get(0).getTitle());
        redisUnavailable.set(false);
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));

        when(repository.findCacheRevisionsByUserId(eq("alice"), any(Sort.class)))
                .thenThrow(new DataAccessResourceFailureException("mongo offline"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> cache.internal("alice", "all", "", () -> fail("must not use stale data")));
    }

    @Test
    void externalCacheDoesNotDependOnMongoOrLocalActivityWrites() {
        AtomicInteger calls = new AtomicInteger();
        var source = (java.util.function.Supplier<List<ActivityResponseExternal>>) () ->
                List.of(new ActivityResponseExternal("1", "external-" + calls.incrementAndGet(), "today", true));
        assertEquals("external-1", cache.external("alice", source).get(0).getTitle());

        aliceActivity.setCacheRevision("changed-by-local-update");
        Activity created = activity("new", "alice", "created", null);
        documents.add(created);
        assertEquals("external-1", cache.external("alice", source).get(0).getTitle());
        assertEquals(1, calls.get());

        when(repository.findCacheRevisionsByUserId(eq("alice"), any(Sort.class)))
                .thenThrow(new DataAccessResourceFailureException("Mongo offline"));
        assertEquals("external-1", cache.external("alice", source).get(0).getTitle());
    }

    @Test
    void legacyKeysAreNotTouchedByUpdate() {
        String oldV1Key = "activities:v1:old-user-key";
        String oldV2Key = "activities:v2:old-user-key";
        stored.put(oldV1Key, "legacy");
        stored.put(oldV2Key, "legacy");

        service().updateActivityKafka(updateEvent("a", "alice"),
                new ActivityWritePayload("new title", null, true));

        assertTrue(stored.containsKey(oldV1Key));
        assertTrue(stored.containsKey(oldV2Key));
        assertEquals(2, stored.size());
    }

    @Test
    void externalCacheHitStillPublishesAudit() {
        AuditLogPublisher audit = mock(AuditLogPublisher.class);
        ActivityService service = service(audit);
        RestTemplate rest = (RestTemplate) ReflectionTestUtils.getField(service, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.createServer(rest);
        server.expect(requestTo("https://fakerestapi.azurewebsites.net/api/v1/Activities"))
                .andRespond(withSuccess("[{\"id\":\"1\",\"title\":\"private\",\"completed\":true}]",
                        org.springframework.http.MediaType.APPLICATION_JSON));
        assertEquals("private", service.listAllActivitiesExternal("alice", "GET").get(0).getTitle());
        assertEquals("private", service.listAllActivitiesExternal("alice", "GET").get(0).getTitle());
        server.verify();
        verify(audit, times(2)).publishSuccess("alice", "GET", 1, null);
    }

    private ActivityService service() {
        return service(mock(AuditLogPublisher.class));
    }

    private String itemKeyFor(String id) {
        return stored.entrySet().stream()
                .filter(entry -> entry.getKey().contains(":item:"))
                .filter(entry -> entry.getValue().contains("\"id\":\"" + id + "\""))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
    }

    private ActivityService service(AuditLogPublisher audit) {
        return new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher, audit,
                mock(ActivityEventPublisher.class), mock(ActivityProducer.class), repository,
                mock(ActivityLogRepository.class), cache);
    }

    private ActivityEvent updateEvent(String id, String user) {
        return ActivityEvent.builder().id(id).userId(user).eventType(ActivityEvent.EventType.UPDATE).build();
    }

    private Activity activity(String id, String user, String revision, String title) {
        Activity activity = new Activity();
        activity.setId(id);
        activity.setUserId(user);
        activity.setCacheRevision(revision);
        activity.setTitle(title);
        activity.setCompleted(false);
        activity.setTimestamp(Instant.parse("2026-01-02T03:04:05Z"));
        return activity;
    }
}
