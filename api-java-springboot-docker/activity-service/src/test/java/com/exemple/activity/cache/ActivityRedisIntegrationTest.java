package com.exemple.activity.cache;

import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.model.Activity;
import com.exemple.activity.repository.ActivityRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testa o cache contra um Redis real na porta indicada pela variável de ambiente. */
@EnabledIfEnvironmentVariable(named = "ACTIVITY_REDIS_INTEGRATION_PORT", matches = "[0-9]+")
class ActivityRedisIntegrationTest {

    /** Verifica criptografia, TTL e invalidação seletiva após atualização e criação, limpando as chaves ao final. */
    @Test
    void updateRemovesItemAndListWithoutDeletingOtherEntries() {
        // Conecta ao Redis configurado e mantém as chaves criadas para limpeza posterior.
        int port = Integer.parseInt(System.getenv("ACTIVITY_REDIS_INTEGRATION_PORT"));
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("127.0.0.1", port));
        Set<String> createdKeys = new java.util.HashSet<>();
        try {
            factory.afterPropertiesSet();
            StringRedisTemplate redis = new StringRedisTemplate(factory);
            redis.afterPropertiesSet();
            ActivityRepository repository = mock(ActivityRepository.class);
            String user = "integration-" + UUID.randomUUID();
            Activity first = activity("first", user, "rev-first", "private title");
            Activity second = activity("second", user, "rev-second", "other title");
            List<Activity> userActivities = new ArrayList<>(List.of(first, second));
            AtomicReference<List<Activity>> revisions = new AtomicReference<>(userActivities);
            when(repository.findCacheRevisionsByUserId(eq(user), any())).thenAnswer(invocation -> revisions.get());
            when(repository.findCacheRevisionByIdAndUserId(anyString(), eq(user))).thenAnswer(invocation ->
                    revisions.get().stream()
                            .filter(item -> invocation.getArgument(0).equals(item.getId()))
                            .findFirst());

            // Obtém as chaves de item e lista para conferir diretamente o conteúdo no Redis.
            ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
            ActivityCache cache = new ActivityCache(redis,
                    new ObjectMapper().registerModule(new JavaTimeModule()), repository, cipher);
            String oldFirstKey = ReflectionTestUtils.invokeMethod(cache, "itemKey", user, "first", "rev-first");
            String secondKey = ReflectionTestUtils.invokeMethod(cache, "itemKey", user, "second", "rev-second");
            String oldListKey = ReflectionTestUtils.invokeMethod(cache, "listKey", user,
                    ReflectionTestUtils.invokeMethod(cache, "revision", user));
            String oldPageKey = ReflectionTestUtils.invokeMethod(cache, "pageListKey", user,
                    ReflectionTestUtils.invokeMethod(cache, "revision", user));
            createdKeys.addAll(List.of(oldFirstKey, secondKey, oldListKey, oldPageKey));

            // Popula itens, lista e páginas; verifica criptografia e TTL de aproximadamente um dia.
            cache.internal(user, "id", "first", () -> List.of(first));
            cache.internal(user, "id", "second", () -> List.of(second));
            cache.internal(user, "all", "", () -> userActivities);
            cache.internalPage(user, 0, 1, () -> List.of(first));
            cache.internalPage(user, 1, 1, () -> List.of(second));
            assertEquals(2L, redis.opsForHash().size(oldPageKey));
            assertFalse(redis.opsForHash().get(oldPageKey, "0:1").toString().contains("private title"));
            Long pageTtl = redis.getExpire(oldPageKey, TimeUnit.SECONDS);
            assertNotNull(pageTtl);
            assertTrue(pageTtl > 86300 && pageTtl <= 86400);

            String serialized = redis.opsForValue().get(oldFirstKey);
            assertNotNull(serialized);
            assertFalse(serialized.contains("private title"));
            assertTrue(serialized.contains("encryptedTitle"));
            Long ttl = redis.getExpire(oldFirstKey, TimeUnit.SECONDS);
            assertNotNull(ttl);
            assertTrue(ttl > 86300 && ttl <= 86400, "TTL was " + ttl);

            // Atualiza a revisão e invalida apenas o item alterado e as listas antigas.
            String previousListRevision = cache.listRevisionBeforeWrite(user);
            first.setTitle("updated private title");
            first.setCacheRevision("rev-first-updated");
            cache.invalidateActivity(user, first.getId(), "rev-first");
            cache.invalidateList(user, previousListRevision);
            String newFirstKey = ReflectionTestUtils.invokeMethod(cache, "itemKey",
                    user, "first", "rev-first-updated");
            String updatedListKey = ReflectionTestUtils.invokeMethod(cache, "listKey", user,
                    ReflectionTestUtils.invokeMethod(cache, "revision", user));
            createdKeys.add(newFirstKey);
            createdKeys.add(updatedListKey);

            assertFalse(redis.hasKey(oldFirstKey));
            assertTrue(redis.hasKey(secondKey));
            assertFalse(redis.hasKey(oldListKey));
            assertFalse(redis.hasKey(oldPageKey));
            assertEquals("updated private title",
                    cache.internal(user, "id", "first", () -> List.of(first)).get(0).getTitle());

            // Uma criação invalida a lista do dono sem apagar itens de outros usuários.
            Activity otherUserActivity = activity("other", "other-" + user, "other-rev", "other user");
            when(repository.findCacheRevisionByIdAndUserId(eq("other"), eq(otherUserActivity.getUserId())))
                    .thenReturn(java.util.Optional.of(otherUserActivity));
            String otherUserKey = ReflectionTestUtils.invokeMethod(cache, "itemKey",
                    otherUserActivity.getUserId(), "other", "other-rev");
            createdKeys.add(otherUserKey);
            cache.internal(otherUserActivity.getUserId(), "id", "other", () -> List.of(otherUserActivity));

            Activity created = activity("created", user, "rev-created", "created title");
            cache.internal(user, "all", "", () -> userActivities);
            String beforeCreate = cache.listRevisionBeforeWrite(user);
            userActivities.add(created);
            revisions.set(userActivities);
            cache.invalidateList(user, beforeCreate);
            cache.internal(user, "all", "", () -> userActivities);
            assertFalse(redis.hasKey(updatedListKey));
            assertTrue(redis.hasKey(secondKey));
            assertTrue(redis.hasKey(otherUserKey));
        } finally {
            // Remove somente as chaves deste teste e encerra a conexão mesmo em caso de falha.
            try {
                if (!createdKeys.isEmpty()) {
                    new StringRedisTemplate(factory).delete(createdKeys);
                }
            } finally {
                factory.destroy();
            }
        }
    }

    /** Cria uma atividade de exemplo com os dados necessários ao teste de integração. */
    private Activity activity(String id, String user, String revision, String title) {
        Activity activity = new Activity();
        activity.setId(id);
        activity.setUserId(user);
        activity.setCacheRevision(revision);
        activity.setTitle(title);
        activity.setTimestamp(Instant.parse("2026-01-02T03:04:05Z"));
        return activity;
    }
}
