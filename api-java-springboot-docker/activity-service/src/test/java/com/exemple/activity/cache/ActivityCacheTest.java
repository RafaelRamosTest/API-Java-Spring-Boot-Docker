package com.exemple.activity.cache;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.dto.ActivityWritePayload;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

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
    private final Map<String, String> stored = new HashMap<>();
    private final AtomicBoolean unavailable = new AtomicBoolean();
    private final ActivityCache cache = new ActivityCache(redis, json, repository, cipher);
    private Activity activity;

    @BeforeEach
    void setup() {
        activity = new Activity();
        activity.setId("a");
        activity.setUserId("alice");
        activity.setTitle("private legacy title");
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(invocation -> {
            if (unavailable.get()) throw new DataAccessResourceFailureException("redis offline");
            return stored.get(invocation.getArgument(0));
        });
        doAnswer(invocation -> {
            if (unavailable.get()) throw new DataAccessResourceFailureException("redis offline");
            stored.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(values).set(anyString(), anyString(), eq(Duration.ofHours(24)));
        doAnswer(i -> List.of(activity)).when(repository).findCacheRevisionsByUserId(eq("alice"), any());
        when(repository.findCacheRevisionsByUserId(eq("bob"), any())).thenReturn(List.of());
    }

    @Test
    void ttlHitsMissesAndIsolatesUsersWithoutCachingLegacyPlaintext() {
        AtomicInteger calls = new AtomicInteger();
        assertEquals("private legacy title", cache.internal("alice", "all", "", () -> {
            calls.incrementAndGet();
            return List.of(activity);
        }).get(0).getTitle());
        Activity hit = cache.internal("alice", "all", "", () -> {
            calls.incrementAndGet();
            return List.of(activity);
        }).get(0);
        assertNull(hit.getTitle());
        assertEquals("private legacy title", cipher.decrypt(hit.getEncryptedTitle(), "a", "alice"));
        assertEquals(1, calls.get());
        assertTrue(stored.values().stream().noneMatch(s -> s.contains("private legacy title")));
        assertTrue(cache.internal("bob", "all", "", List::of).isEmpty());
        verify(values, times(2)).set(anyString(), anyString(), eq(Duration.ofHours(24)));
    }

    @Test
    void redisFailureFallsBackAndNextRequestRetries() {
        AtomicInteger calls = new AtomicInteger();
        unavailable.set(true);
        cache.internal("alice", "all", "", () -> { calls.incrementAndGet(); return List.of(activity); });
        assertTrue(stored.isEmpty());
        unavailable.set(false);
        cache.internal("alice", "all", "", () -> { calls.incrementAndGet(); return List.of(activity); });
        cache.internal("alice", "all", "", () -> { calls.incrementAndGet(); return List.of(activity); });
        assertEquals(2, calls.get());
        assertEquals(1, stored.size());
    }

    @Test
    void persistenceChangesRevisionEvenWhenRedisIsUnavailableAndNoCleanupRuns() {
        when(repository.findByIdAndUserId("a", "alice")).thenReturn(Optional.of(activity));
        when(repository.findAllByUserId(eq("alice"), any())).thenAnswer(i -> List.of(activity));
        AuditLogPublisher audit = mock(AuditLogPublisher.class);
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher, audit,
                mock(ActivityEventPublisher.class), mock(ActivityProducer.class), repository,
                mock(ActivityLogRepository.class), cache);
        assertEquals("private legacy title", service.listAllActivitiesInternal("alice", "GET").get(0).getTitle());
        service.listAllActivitiesInternal("alice", "GET");
        verify(audit, times(2)).publishSuccess("alice", "GET", 1, null);
        unavailable.set(true);
        service.updateActivityKafka(ActivityEvent.builder().id("a").userId("alice")
                .eventType(ActivityEvent.EventType.UPDATE).build(), new ActivityWritePayload("new title", null, true));
        verify(repository).save(activity);
        assertNotNull(activity.getCacheRevision());
        unavailable.set(false);
        assertEquals("new title", service.listAllActivitiesInternal("alice", "GET").get(0).getTitle());
        assertEquals(2, stored.size());
    }

    @Test
    void readRacingWithPersistenceCannotPopulateNewGeneration() {
        AtomicInteger calls = new AtomicInteger();
        cache.internal("alice", "all", "", () -> {
            calls.incrementAndGet();
            activity.setCacheRevision("new-generation");
            return List.of(activity);
        });
        assertTrue(stored.isEmpty());
        cache.internal("alice", "all", "", () -> { calls.incrementAndGet(); return List.of(activity); });
        cache.internal("alice", "all", "", () -> { calls.incrementAndGet(); return List.of(activity); });
        assertEquals(2, calls.get());
    }

    @Test
    void delayedReadCannotOverwriteCacheAfterConcurrentPersistence() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var oldRead = executor.submit(() -> cache.internal("alice", "all", "", () -> {
                reading.countDown();
                try {
                    if (!resume.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timeout");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return List.of(activity);
            }));
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            activity.setCacheRevision("persisted");
            activity.setTitle("after");
            cache.internal("alice", "all", "", () -> List.of(activity));
            resume.countDown();
            oldRead.get(5, TimeUnit.SECONDS);
            assertEquals(1, stored.size());
            Activity hit = cache.internal("alice", "all", "", () -> fail("expected cache hit")).get(0);
            assertEquals("after", cipher.decrypt(hit.getEncryptedTitle(), "a", "alice"));
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void idCacheAndCreatePersistenceUseDifferentGenerations() {
        when(repository.findByIdAndUserId("a", "alice")).thenReturn(Optional.of(activity));
        when(repository.findById("new")).thenReturn(Optional.empty());
        AuditLogPublisher audit = mock(AuditLogPublisher.class);
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher, audit,
                mock(ActivityEventPublisher.class), mock(ActivityProducer.class), repository,
                mock(ActivityLogRepository.class), cache);
        service.getActivityById("a", "alice", "GET");
        service.getActivityById("a", "alice", "GET");
        assertThrows(ResourceNotFoundException.class, () -> service.getActivityById("a", "bob", "GET"));
        verify(repository, times(1)).findByIdAndUserId("a", "alice");
        verify(audit, times(2)).publishSuccess("alice", "GET", 1, "a");
        Activity created = new Activity();
        created.setId("new");
        created.setUserId("alice");
        service.saveActivityKafka(created, new ActivityWritePayload("created", null, true));
        assertNotNull(created.getCacheRevision());
        verify(repository).insert(created);
        when(repository.findCacheRevisionsByUserId(eq("alice"), any()))
                .thenReturn(List.of(activity, created));
        service.getActivityById("a", "alice", "GET");
        verify(repository, times(2)).findByIdAndUserId("a", "alice");
    }

    @Test
    void externalTitlesAreEncryptedAndHitsArePerUser() {
        AtomicInteger calls = new AtomicInteger();
        var source = (java.util.function.Supplier<List<ActivityResponseExternal>>) () -> {
            calls.incrementAndGet();
            return List.of(new ActivityResponseExternal("1", "external private", "today", true));
        };
        assertEquals("external private", cache.external("alice", source).get(0).getTitle());
        assertEquals("external private", cache.external("alice", source).get(0).getTitle());
        cache.external("bob", source);
        assertEquals(2, calls.get());
        assertTrue(stored.values().stream().noneMatch(s -> s.contains("external private")));
    }

    @Test
    void externalCacheInvalidatesOnlyAfterCreateAndUpdatePersistence() {
        when(repository.findById("new")).thenReturn(Optional.empty());
        when(repository.findByIdAndUserId("a", "alice")).thenReturn(Optional.of(activity));
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher,
                mock(AuditLogPublisher.class), mock(ActivityEventPublisher.class), mock(ActivityProducer.class),
                repository, mock(ActivityLogRepository.class), cache);
        AtomicInteger calls = new AtomicInteger();
        var source = (java.util.function.Supplier<List<ActivityResponseExternal>>) () ->
                List.of(new ActivityResponseExternal("1", "result-" + calls.incrementAndGet(), "today", true));
        assertEquals("result-1", cache.external("alice", source).get(0).getTitle());
        assertEquals("result-2", cache.external("bob", source).get(0).getTitle());

        service.updateActivity("a", new com.exemple.activity.dto.ActivityUpdateRequest(null, true), "alice", "PUT");
        assertEquals("result-1", cache.external("alice", source).get(0).getTitle());
        service.updateActivityKafka(ActivityEvent.builder().id("a").userId("alice")
                .eventType(ActivityEvent.EventType.UPDATE).build(), new ActivityWritePayload(null, null, true));
        verify(repository).save(activity);
        assertEquals("result-3", cache.external("alice", source).get(0).getTitle());
        assertEquals("result-2", cache.external("bob", source).get(0).getTitle());

        Activity created = new Activity();
        created.setId("new");
        created.setUserId("alice");
        service.saveActivityKafka(created, new ActivityWritePayload("created", null, true));
        verify(repository).insert(created);
        when(repository.findCacheRevisionsByUserId(eq("alice"), any()))
                .thenReturn(List.of(activity, created));
        assertEquals("result-4", cache.external("alice", source).get(0).getTitle());
        assertEquals("result-2", cache.external("bob", source).get(0).getTitle());
    }

    @Test
    void externalReadRacingWithPersistenceDoesNotPopulateObsoleteGeneration() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var oldRead = executor.submit(() -> cache.external("alice", () -> {
                reading.countDown();
                try {
                    if (!resume.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timeout");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return List.of(new ActivityResponseExternal("1", "old", "today", true));
            }));
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            activity.setCacheRevision("persisted");
            cache.external("alice", () -> List.of(new ActivityResponseExternal("1", "new", "today", true)));
            resume.countDown();
            assertEquals("old", oldRead.get(5, TimeUnit.SECONDS).get(0).getTitle());
            assertEquals(1, stored.size());
            assertEquals("new", cache.external("alice", () -> fail("expected cache hit")).get(0).getTitle());
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void externalRetriesAfterRedisFailure() {
        AtomicInteger calls = new AtomicInteger();
        var source = (java.util.function.Supplier<List<ActivityResponseExternal>>) () -> {
            calls.incrementAndGet();
            return List.of(new ActivityResponseExternal("1", "private", "today", true));
        };
        unavailable.set(true);
        assertEquals("private", cache.external("alice", source).get(0).getTitle());
        unavailable.set(false);
        cache.external("alice", source);
        cache.external("alice", source);
        assertEquals(2, calls.get());
    }

    @Test
    void externalSkipsExistingCacheWhenMongoRevisionIsUnavailableAndRecovers() {
        AtomicInteger calls = new AtomicInteger();
        var source = (java.util.function.Supplier<List<ActivityResponseExternal>>) () ->
                List.of(new ActivityResponseExternal("1", "result-" + calls.incrementAndGet(), "today", true));
        assertEquals("result-1", cache.external("alice", source).get(0).getTitle());
        when(repository.findCacheRevisionsByUserId(eq("alice"), any()))
                .thenThrow(new DataAccessResourceFailureException("Mongo offline"));
        assertEquals("result-2", cache.external("alice", source).get(0).getTitle());
        assertEquals(1, stored.size());
        verify(values, times(1)).get(anyString());
        doAnswer(i -> List.of(activity)).when(repository).findCacheRevisionsByUserId(eq("alice"), any());
        assertEquals("result-1", cache.external("alice", source).get(0).getTitle());
        assertEquals(2, calls.get());
    }

    @Test
    void externalReturnsSourceWhenRevisionRecheckFailsWithoutCaching() {
        when(repository.findCacheRevisionsByUserId(eq("alice"), any()))
                .thenReturn(List.of(activity))
                .thenThrow(new DataAccessResourceFailureException("Mongo offline"));
        assertEquals("fresh", cache.external("alice", () ->
                List.of(new ActivityResponseExternal("1", "fresh", "today", true))).get(0).getTitle());
        assertTrue(stored.isEmpty());
        verify(values, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void externalSourceFailureIsNotMaskedWhenMongoUnavailable() {
        when(repository.findCacheRevisionsByUserId(eq("alice"), any()))
                .thenThrow(new DataAccessResourceFailureException("Mongo offline"));
        IllegalStateException error = new IllegalStateException("external source failed");
        assertSame(error, assertThrows(IllegalStateException.class, () ->
                cache.external("alice", () -> { throw error; })));
        verifyNoInteractions(redis);
    }

    @Test
    void externalWriteAfterRevisionCheckCannotOverwriteNewGeneration() {
        AtomicBoolean firstWrite = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (firstWrite.getAndSet(false)) activity.setCacheRevision("persisted");
            stored.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(values).set(anyString(), anyString(), eq(Duration.ofHours(24)));
        cache.external("alice", () -> List.of(new ActivityResponseExternal("1", "old", "today", true)));
        assertEquals("new", cache.external("alice", () ->
                List.of(new ActivityResponseExternal("1", "new", "today", true))).get(0).getTitle());
        assertEquals("new", cache.external("alice", () -> fail("expected cache hit")).get(0).getTitle());
        assertEquals(2, stored.size());
    }

    @Test
    void corruptCachedJsonFallsBackToExternalSource() {
        when(values.get(anyString())).thenReturn("{invalid");
        assertEquals("fresh", cache.external("alice", () ->
                List.of(new ActivityResponseExternal("1", "fresh", "today", true))).get(0).getTitle());
    }

    @Test
    void programmingErrorsFromRedisAreNotSwallowed() {
        when(values.get(anyString())).thenThrow(new NullPointerException("programming error"));
        assertThrows(NullPointerException.class, () -> cache.external("alice", List::of));
        doReturn(null).when(values).get(anyString());
        doThrow(new NullPointerException("programming error"))
                .when(values).set(anyString(), anyString(), eq(Duration.ofHours(24)));
        assertThrows(NullPointerException.class, () -> cache.external("alice", List::of));
    }

    @Test
    void missingUserNeverAccessesCacheOrSource() {
        assertThrows(IllegalArgumentException.class, () -> cache.internal("", "all", "", List::of));
        assertThrows(IllegalArgumentException.class, () -> cache.external(null, List::of));
        verifyNoInteractions(redis, repository);
    }

    @Test
    void externalCacheHitStillPublishesAudit() {
        AuditLogPublisher audit = mock(AuditLogPublisher.class);
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher, audit,
                mock(ActivityEventPublisher.class), mock(ActivityProducer.class), repository,
                mock(ActivityLogRepository.class), cache);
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
}
