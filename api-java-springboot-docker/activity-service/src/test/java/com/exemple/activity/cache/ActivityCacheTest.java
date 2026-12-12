package com.exemple.activity.cache;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.repository.ActivityLogRepository;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.service.ActivityKafkaPersistenceService;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.ExternalActivityClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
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

/** Testa o cache de atividades e sua invalidação com Redis e repositórios simulados pelo Mockito. */
class ActivityCacheTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final org.springframework.data.mongodb.core.MongoTemplate mongo = mock(org.springframework.data.mongodb.core.MongoTemplate.class);
    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
    private final Map<String, String> stored = new ConcurrentHashMap<>();
    private final List<Activity> documents = new ArrayList<>();
    private final AtomicBoolean redisUnavailable = new AtomicBoolean();
    private final ActivityCache cache = new ActivityCache(redis, json, repository, cipher);
    private Activity aliceActivity;

    /** Prepara dados e simula em memória operações Redis e consultas e escritas no repositório. */
    @BeforeEach
    void setup() {
        // Reinicia o armazenamento simulado e prepara uma atividade com revisão conhecida.
        when(mongo.updateFirst(any(), any(), eq(Activity.class))).thenReturn(com.mongodb.client.result.UpdateResult.acknowledged(1, 1L, null));
        stored.clear();
        documents.clear();
        aliceActivity = activity("a", "alice", "rev-a", "private title");
        documents.add(aliceActivity);

        // Os mocks usam o mapa como Redis e a flag para reproduzir indisponibilidade.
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
        // As consultas e gravações simuladas operam sobre a lista de documentos em memória.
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
        doAnswer(invocation -> {
            Activity activity = invocation.getArgument(0);
            documents.add(activity);
            return activity;
        }).when(repository).insert(any(Activity.class));
        doAnswer(invocation -> invocation.getArgument(0)).when(repository).save(any(Activity.class));
    }

    /** Verifica títulos criptografados e isolamento do cache entre usuários. */
    @Test
    void internalCacheEncryptsTitlesAndSeparatesUsers() {
        // A primeira leitura usa a origem; a segunda deve recuperar o conteúdo cifrado do cache.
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

        // A lista de outro usuário recebe sua própria entrada, mesmo quando está vazia.
        when(repository.findCacheRevisionsByUserId(eq("bob"), any(Sort.class))).thenReturn(List.of());
        assertTrue(cache.internal("bob", "all", "", List::of).isEmpty());
        assertEquals(2, stored.size());
    }

    /** Verifica invalidação seletiva após salvar uma atualização, preservando outras entradas. */
    @Test
    void updateDeletesOldItemAndListButPreservesOtherItemsAndUsers() {
        // Preenche o cache de dois usuários para distinguir as entradas que devem sobreviver.
        Activity anotherAliceActivity = activity("b", "alice", "rev-b", "other title");
        Activity bobActivity = activity("c", "bob", "rev-c", "bob title");
        documents.add(anotherAliceActivity);
        documents.add(bobActivity);

        cache.internal("alice", "id", "a", () -> List.of(aliceActivity));
        cache.internal("alice", "id", "b", () -> List.of(anotherAliceActivity));
        cache.internal("bob", "id", "c", () -> List.of(bobActivity));
        cache.internal("alice", "all", "", () -> List.of(aliceActivity, anotherAliceActivity));

        String oldItemKey = itemKeyFor("a");
        String oldListKey = stored.keySet().stream().filter(key -> key.contains(":list:")).findFirst().orElseThrow();
        String otherItemKey = itemKeyFor("b");
        String bobItemKey = itemKeyFor("c");

        // Atualiza pelo serviço de persistência e verifica que salvar antecede a invalidação.
        ActivityKafkaPersistenceService service = persistence();
        service.updateActivityKafka(updateEvent("a", "alice"), new ActivityWritePayload("new title", null, true));

        assertFalse(stored.containsKey(oldItemKey));
        assertTrue(stored.containsKey(otherItemKey));
        assertTrue(stored.containsKey(bobItemKey));
        assertFalse(stored.containsKey(oldListKey));
        verify(redis).delete(oldItemKey);
        verify(redis).delete(oldListKey);
        verify(redis, times(3)).delete(anyString());
        var persistenceThenCleanup = inOrder(repository, mongo, redis);
        persistenceThenCleanup.verify(mongo).updateFirst(any(), any(), eq(Activity.class));
        persistenceThenCleanup.verify(redis).delete(oldItemKey);
        persistenceThenCleanup.verify(redis).delete(oldListKey);

        Activity updated = cache.internal("alice", "id", "a", () -> List.of(aliceActivity)).get(0);
        assertEquals("new title", cipher.decrypt(updated.getEncryptedTitle(), "a", "alice"));
    }

    /** Verifica que uma criação invalida a lista antiga e preserva os itens existentes. */
    @Test
    void createDeletesOldListButPreservesExistingItemKeys() {
        // Armazena uma lista e um item antes de persistir uma atividade nova.
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        cache.internal("alice", "id", "a", () -> List.of(aliceActivity));
        int previousKeyCount = stored.size();
        String oldListKey = stored.keySet().stream().filter(key -> key.contains(":list:")).findFirst().orElseThrow();
        String oldItemKey = itemKeyFor("a");

        Activity created = activity("new", "alice", null, null);
        ActivityKafkaPersistenceService service = persistence();
        service.saveActivityKafka(created, new ActivityWritePayload("created", null, true));

        // A lista antiga é descartada, enquanto a chave do item anterior permanece.
        verify(redis).delete(oldListKey);
        verify(redis, times(2)).delete(anyString());
        assertFalse(stored.containsKey(oldListKey));
        assertTrue(stored.containsKey(oldItemKey));
        assertEquals(previousKeyCount - 1, stored.size());
        assertNotNull(created.getCacheRevision());

        List<Activity> freshList = cache.internal("alice", "all", "", () -> List.copyOf(documents));
        assertEquals(2, freshList.size());
        assertEquals(previousKeyCount, stored.size());
    }

    /** Verifica que item inexistente ou de outro usuário é rejeitado antes de acessar o Redis. */
    @Test
    void missingOrForeignItemReturns404WithoutReadingRedisOrReturningCachedData() {
        // A checagem de propriedade no repositório antecede qualquer acesso ao cache.
        assertThrows(ResourceNotFoundException.class, () ->
                cache.internal("alice", "id", "missing", List::of));
        assertThrows(ResourceNotFoundException.class, () ->
                cache.internal("bob", "id", "a", List::of));
        verifyNoInteractions(redis);
    }

    /** Verifica a leitura e o cache de item legado sem revisão. */
    @Test
    void legacyMongoItemWithoutRevisionRemainsReadableUntilItsFirstUpdate() {
        // Um registro legado sem revisão deve funcionar tanto na origem quanto no cache cifrado.
        aliceActivity.setCacheRevision(null);
        assertEquals("private title",
                cache.internal("alice", "id", "a", () -> List.of(aliceActivity)).get(0).getTitle());
        assertEquals("private title", cipher.decrypt(
                cache.internal("alice", "id", "a", () -> fail("expected cache hit")).get(0).getEncryptedTitle(),
                "a", "alice"));
    }

    /** Verifica nova leitura da lista quando sua revisão muda durante a consulta. */
    @Test
    void concurrentListReadRetriesAgainstTheNewCollectiveRevision() {
        // A primeira leitura devolve uma versão antiga enquanto altera a revisão no repositório.
        AtomicInteger sourceCalls = new AtomicInteger();
        List<Activity> result = cache.internal("alice", "all", "", () -> {
            if (sourceCalls.incrementAndGet() == 1) {
                aliceActivity.setTitle("new title");
                aliceActivity.setCacheRevision("new-revision");
                return List.of(activity("a", "alice", "rev-a", "stale"));
            }
            return List.of(aliceActivity);
        });

        // A revisão mudou: o cache deve repetir a consulta e guardar apenas a versão atual.
        assertEquals(2, sourceCalls.get());
        assertEquals("new title", result.get(0).getTitle());
        assertEquals(1, stored.size());
    }

    /** Verifica o descarte e a nova leitura de lista gravada durante atualização concorrente. */
    @Test
    void listWrittenAfterConcurrentUpdateIsRemovedAndRetried() {
        // O mock altera a revisão durante a primeira gravação no Redis.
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

    /** Verifica que falha ao limpar o Redis não impede a escrita nem reutiliza a lista antiga. */
    @Test
    void cleanupFailureDoesNotFailWriteAndOldListIsNotUsed() {
        // Simula falha na exclusão após preencher o cache e atualizar o documento.
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        redisUnavailable.set(true);
        persistence().updateActivityKafka(updateEvent("a", "alice"),
                new ActivityWritePayload("new title", null, true));
        redisUnavailable.set(false);

        // A nova revisão impede usar a entrada antiga, mesmo que ela continue armazenada.
        Activity updated = cache.internal("alice", "all", "", () -> List.of(aliceActivity)).get(0);
        assertEquals("new title", cipher.decrypt(updated.getEncryptedTitle(), "a", "alice"));
        assertEquals(2, stored.size());
    }

    /** Verifica que falha ao salvar no MongoDB preserva a lista em cache. */
    @Test
    void failedMongoWriteKeepsOldList() {
        // Se a gravação falha, a lista existente não deve ser invalidada.
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        when(mongo.updateFirst(any(), any(), eq(Activity.class))).thenThrow(new DataAccessResourceFailureException("mongo offline"));
        assertThrows(DataAccessResourceFailureException.class, () ->
                persistence().updateActivityKafka(updateEvent("a", "alice"),
                        new ActivityWritePayload("new title", null, true)));
        verify(redis, never()).delete(anyString());
        assertEquals(1, stored.size());
    }

    /** Verifica que falha ao obter a revisão da lista não impede criação ou atualização. */
    @Test
    void revisionCaptureFailureDoesNotPreventCreateOrUpdate() {
        // A consulta de revisão falha, mas as escritas no repositório ainda devem acontecer.
        when(repository.findCacheRevisionsByUserId(eq("alice"), any(Sort.class)))
                .thenThrow(new DataAccessResourceFailureException("revision unavailable"));
        Activity created = activity("new", "alice", null, null);
        persistence().saveActivityKafka(created, new ActivityWritePayload("created", null, true));
        persistence().updateActivityKafka(updateEvent("a", "alice"),
                new ActivityWritePayload("updated", null, true));
        verify(repository).insert(created);
        verify(mongo).updateFirst(any(), any(), eq(Activity.class));
        verify(redis, times(1)).delete(anyString());
    }

    /** Verifica que falha na inserção preserva a lista em cache. */
    @Test
    void failedInsertKeepsOldList() {
        // Uma inserção rejeitada pelo MongoDB não deve remover a lista anterior.
        cache.internal("alice", "all", "", () -> List.of(aliceActivity));
        when(repository.insert(any(Activity.class))).thenThrow(new DataAccessResourceFailureException("mongo offline"));
        Activity created = activity("new", "alice", null, null);
        assertThrows(DataAccessResourceFailureException.class,
                () -> persistence().saveActivityKafka(created, new ActivityWritePayload("created", null, true)));
        verify(redis, never()).delete(anyString());
        assertEquals(1, stored.size());
    }

    /** Verifica nova leitura de item quando sua revisão muda durante a consulta. */
    @Test
    void concurrentItemReadRetriesUsingThePersistedItemRevision() {
        // Muda a revisão durante a primeira consulta para reproduzir atualização concorrente.
        AtomicInteger sourceCalls = new AtomicInteger();
        List<Activity> result = cache.internal("alice", "id", "a", () -> {
            if (sourceCalls.incrementAndGet() == 1) {
                aliceActivity.setCacheRevision("updated-revision");
                aliceActivity.setTitle("updated title");
                return List.of(activity("a", "alice", "rev-a", "stale"));
            }
            return List.of(aliceActivity);
        });

        // A segunda consulta devolve o item atualizado e substitui o resultado antigo.
        assertEquals(2, sourceCalls.get());
        assertEquals("updated title", result.get(0).getTitle());
        assertEquals(1, stored.size());
    }

    /** Verifica que mudanças repetidas de revisão geram erro em vez de dados não verificados. */
    @Test
    void repeatedRevisionChangesFailRatherThanReturnAnUnverifiedSnapshot() {
        // Mudar a revisão em toda tentativa impede confirmar um retrato consistente.
        assertThrows(DependencyUnavailableException.class, () -> cache.internal("alice", "all", "", () -> {
            aliceActivity.setCacheRevision("revision-" + System.nanoTime());
            return List.of(aliceActivity);
        }));
    }

    /** Verifica fallback sem Redis e recusa de cache quando a revisão do MongoDB está indisponível. */
    @Test
    void redisOutageFallsBackToMongoButMongoRevisionOutageDoesNotServeCache() {
        // Redis indisponível permite ler a origem; revisão indisponível não permite confiar no cache.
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

    /** Verifica que atualizações não removem chaves de versões legadas do cache. */
    @Test
    void legacyKeysAreNotTouchedByUpdate() {
        // Chaves de versões anteriores não pertencem à estratégia atual de invalidação.
        String oldV1Key = "activities:v1:old-user-key";
        String oldV2Key = "activities:v2:old-user-key";
        stored.put(oldV1Key, "legacy");
        stored.put(oldV2Key, "legacy");

        persistence().updateActivityKafka(updateEvent("a", "alice"),
                new ActivityWritePayload("new title", null, true));

        assertTrue(stored.containsKey(oldV1Key));
        assertTrue(stored.containsKey(oldV2Key));
        assertEquals(2, stored.size());
    }

    /** Verifica que cada consulta externa acessa a origem e gera auditoria sem usar Redis. */
    @Test
    void externalQueriesAlwaysUseSourceAndPublishAuditWithoutRedis() {
        // O servidor simulado devolve valores diferentes para duas chamadas à API externa.
        AuditLogPublisher audit = mock(AuditLogPublisher.class);
        RestTemplate rest = new RestTemplate();
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher, audit,
                mock(ActivityEventPublisher.class), repository, cache,
                new ExternalActivityClient(rest, "https://fakerestapi.azurewebsites.net/api/v1/Activities",
                        io.github.resilience4j.circuitbreaker.CircuitBreaker.ofDefaults("test")), mock(com.exemple.activity.service.OperationTrackingService.class));
        MockRestServiceServer server = MockRestServiceServer.createServer(rest);
        server.expect(requestTo("https://fakerestapi.azurewebsites.net/api/v1/Activities"))
                .andRespond(withSuccess("[{\"id\":\"1\",\"title\":\"private\",\"completed\":true}]",
                        org.springframework.http.MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://fakerestapi.azurewebsites.net/api/v1/Activities"))
                .andRespond(withSuccess("[{\"id\":\"1\",\"title\":\"updated\",\"completed\":true}]",
                        org.springframework.http.MediaType.APPLICATION_JSON));
        // As duas respostas devem vir da origem e gerar auditoria sem consultar Redis ou MongoDB.
        assertEquals("private", service.listAllActivitiesExternal("alice", "GET").get(0).getTitle());
        assertEquals("updated", service.listAllActivitiesExternal("alice", "GET").get(0).getTitle());
        server.verify();
        verify(audit, times(2)).publishSuccess("alice", "GET", 1, null);
        verifyNoInteractions(redis, repository);
    }

    /** Monta o serviço de persistência com as dependências do teste. */
    private ActivityKafkaPersistenceService persistence() {
        return new ActivityKafkaPersistenceService(Mappers.getMapper(ActivityMapper.class), cipher,
                repository, mock(ActivityLogRepository.class), cache, mongo);
    }

    /** Localiza a chave armazenada para o item com o ID informado. */
    private String itemKeyFor(String id) {
        // Localiza a entrada pelo ID serializado, sem depender da composição exata da chave.
        return stored.entrySet().stream()
                .filter(entry -> entry.getKey().contains(":item:"))
                .filter(entry -> entry.getValue().contains("\"id\":\"" + id + "\""))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow();
    }

    /** Cria um evento de atualização para o item e usuário informados. */
    private ActivityEvent updateEvent(String id, String user) {
        return ActivityEvent.builder().id(id).userId(user).eventType(ActivityEvent.EventType.UPDATE).build();
    }

    /** Cria uma atividade de exemplo com dados e revisão controlados. */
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
