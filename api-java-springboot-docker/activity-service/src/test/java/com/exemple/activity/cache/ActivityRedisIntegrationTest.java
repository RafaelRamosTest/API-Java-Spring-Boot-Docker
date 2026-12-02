package com.exemple.activity.cache;

import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.model.Activity;
import com.exemple.activity.repository.ActivityRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.lettuce.core.KillArgs;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ACTIVITY_REDIS_INTEGRATION_PORT", matches = "[0-9]+")
class ActivityRedisIntegrationTest {

    @Test
    void serializesProtectedActivitiesWithTtlAndReconnectsAfterDisconnect() throws Exception {
        int port = Integer.parseInt(System.getenv("ACTIVITY_REDIS_INTEGRATION_PORT"));
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("127.0.0.1", port));
        RedisClient admin = RedisClient.create("redis://127.0.0.1:" + port);
        Set<String> created = new HashSet<>();
        try {
            factory.afterPropertiesSet();
            StringRedisTemplate redis = new StringRedisTemplate(factory);
            redis.afterPropertiesSet();
            Set<String> before = redis.keys("activities:v1:*");
            ActivityRepository repository = mock(ActivityRepository.class);
            String user = "integration-" + UUID.randomUUID();
            Activity activity = new Activity();
            activity.setId("activity");
            activity.setUserId(user);
            activity.setTitle("private title");
            activity.setTimestamp(Instant.parse("2026-01-02T03:04:05Z"));
            activity.setCacheRevision("rev");
            when(repository.findCacheRevisionsByUserId(eq(user), any())).thenReturn(List.of(activity));
            ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
            ActivityCache cache = new ActivityCache(redis, new ObjectMapper().registerModule(new JavaTimeModule()),
                    repository, cipher);
            AtomicInteger queries = new AtomicInteger();
            cache.internal(user, "all", "", () -> { queries.incrementAndGet(); return List.of(activity); });

            created.addAll(redis.keys("activities:v1:*"));
            created.removeAll(before);
            assertEquals(1, created.size());
            String key = created.iterator().next();
            String serialized = redis.opsForValue().get(key);
            assertNotNull(serialized);
            assertFalse(serialized.contains("private title"));
            assertTrue(serialized.contains("encryptedTitle"));
            Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
            assertNotNull(ttl);
            assertTrue(ttl > 86300 && ttl <= 86400, "TTL was " + ttl);
            Activity hit = cache.internal(user, "all", "", () -> fail("expected cache hit")).get(0);
            assertEquals(activity.getTimestamp(), hit.getTimestamp());
            assertEquals("private title", cipher.decrypt(hit.getEncryptedTitle(), hit.getId(), user));

            Long clientId = redis.execute((RedisCallback<Long>) connection -> {
                @SuppressWarnings("unchecked")
                RedisAsyncCommands<byte[], byte[]> nativeCommands =
                        (RedisAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
                return nativeCommands.getStatefulConnection().sync().clientId();
            });
            try (StatefulRedisConnection<String, String> control = admin.connect()) {
                assertEquals(1L, control.sync().clientKill(KillArgs.Builder.id(clientId)));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean reconnected = false;
            while (System.nanoTime() < deadline) {
                try {
                    if ("PONG".equals(redis.execute((RedisCallback<String>) connection -> connection.ping()))) {
                        reconnected = true;
                        break;
                    }
                } catch (org.springframework.dao.DataAccessException e) {
                    Thread.sleep(100);
                }
            }
            assertTrue(reconnected, "Redis client did not reconnect within 10 seconds");
            Activity afterReconnect = cache.internal(user, "all", "", () -> {
                queries.incrementAndGet();
                return List.of(activity);
            }).get(0);
            assertEquals("private title", cipher.decrypt(afterReconnect.getEncryptedTitle(), afterReconnect.getId(), user));
            assertEquals(1, queries.get());
        } finally {
            try {
                if (!created.isEmpty()) new StringRedisTemplate(factory).delete(created);
            } finally {
                factory.destroy();
                admin.shutdown();
            }
        }
    }
}
