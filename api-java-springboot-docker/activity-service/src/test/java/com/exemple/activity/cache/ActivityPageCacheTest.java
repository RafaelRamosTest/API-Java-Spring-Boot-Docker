package com.exemple.activity.cache;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityListResponse;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.ExternalActivityClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testa o cache paginado com Redis e repositório simulados pelo Mockito. */
class ActivityPageCacheTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final Map<String, Map<String, String>> entries = new ConcurrentHashMap<>();
    private final List<Activity> documents = new ArrayList<>();
    private final AtomicBoolean unavailable = new AtomicBoolean();
    private final ActivityCache cache = new ActivityCache(redis,
            new ObjectMapper().registerModule(new JavaTimeModule()), repository, cipher);

    /** Prepara atividades e simula operações Redis e revisões do repositório em memória. */
    @BeforeEach
    void setup() {
        // Cria documentos suficientes para mais de duas páginas e filtra revisões por usuário.
        for (int i = 0; i < 21; i++) {
            documents.add(activity("id-" + i, "alice", "r-" + i));
        }
        when(repository.findCacheRevisionsByUserId(anyString(), any(Sort.class))).thenAnswer(invocation -> {
            String user = invocation.getArgument(0);
            return documents.stream().filter(a -> user.equals(a.getUserId())).toList();
        });
        // O mapa representa hashes Redis; a flag permite simular indisponibilidade.
        when(redis.opsForHash()).thenReturn(hashes);
        when(hashes.get(anyString(), any())).thenAnswer(invocation -> {
            if (unavailable.get()) throw new DataAccessResourceFailureException("offline");
            return entries.getOrDefault(invocation.getArgument(0), Map.of()).get(invocation.getArgument(1));
        });
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any())).thenAnswer(invocation -> {
            if (unavailable.get()) throw new DataAccessResourceFailureException("offline");
            List<String> keys = invocation.getArgument(1);
            String field = invocation.getArgument(2);
            String value = invocation.getArgument(3);
            assertEquals("86400", invocation.getArgument(4));
            entries.computeIfAbsent(keys.get(0), key -> new ConcurrentHashMap<>()).put(field, value);
            return 1L;
        });
        when(redis.delete(anyString())).thenAnswer(invocation -> {
            if (unavailable.get()) throw new DataAccessResourceFailureException("offline");
            return entries.remove(invocation.getArgument(0)) != null;
        });
    }

    /** Verifica chave compartilhada entre páginas, isolamento por usuário e ausência de texto aberto. */
    @Test
    void pagesShareOneInvalidatableKeyWithoutSharingUsersOrPlaintext() {
        // Preenche duas páginas de Alice e inspeciona a chave e os valores armazenados.
        cache.internalPage("alice", 0, 10, () -> documents.subList(0, 10));
        cache.internalPage("alice", 1, 10, () -> documents.subList(10, 20));
        assertEquals(1, entries.size());
        assertEquals(2, entries.values().iterator().next().size());
        assertTrue(entries.values().iterator().next().values().stream().noneMatch(v -> v.contains("private title")));
        assertEquals(10, cache.internalPage("alice", 1, 10, () -> fail("cache miss")).activities().size());
        assertEquals(0, cache.internalPage("bob", 0, 10, () -> fail("empty user")).totalElements());

        // Uma revisão alterada invalida o conjunto de páginas antes da próxima leitura.
        String oldRevision = cache.listRevisionBeforeWrite("alice");
        documents.get(0).setCacheRevision("updated");
        cache.invalidateList("alice", oldRevision);
        assertTrue(entries.isEmpty());
        assertEquals(10, cache.internalPage("alice", 0, 10, () -> documents.subList(0, 10)).activities().size());
    }

    /** Verifica nova tentativa após escrita concorrente e fallback quando o Redis falha. */
    @Test
    void retriesOnConcurrentWriteAndFallsBackWhenRedisIsUnavailable() {
        // A primeira consulta altera a revisão para forçar uma segunda tentativa.
        AtomicInteger calls = new AtomicInteger();
        var result = cache.internalPage("alice", 0, 10, () -> {
            if (calls.incrementAndGet() == 1) {
                documents.add(activity("new", "alice", "new-revision"));
            }
            return documents.subList(0, 10);
        });
        assertEquals(2, calls.get());
        assertEquals(22, result.totalElements());
        // Sem Redis, a origem ainda fornece os dados; página fora do intervalo fica vazia.
        unavailable.set(true);
        assertEquals(22, cache.internalPage("alice", 1, 10, () -> documents.subList(10, 20)).totalElements());
        assertEquals(0, cache.internalPage("alice", Integer.MAX_VALUE, 10, () -> fail("outside range"))
                .activities().size());
    }

    /** Verifica que falha na invalidação não permite reutilizar páginas antigas nem afeta outro usuário. */
    @Test
    void stalePagesAreUnreachableAfterFailedInvalidationAndUsersRemainIsolated() {
        // A falha de exclusão deixa a chave antiga no mapa, mas muda a revisão de Alice.
        documents.add(activity("bob-id", "bob", "bob-rev"));
        cache.internalPage("alice", 0, 10, () -> documents.subList(0, 10));
        cache.internalPage("bob", 0, 10, () -> List.of(documents.get(21)));
        String oldRevision = cache.listRevisionBeforeWrite("alice");
        documents.get(0).setCacheRevision("updated-revision");
        unavailable.set(true);
        cache.invalidateList("alice", oldRevision);
        unavailable.set(false);
        // Alice precisa recarregar, enquanto a página em cache de Bob continua acessível.
        AtomicInteger calls = new AtomicInteger();
        cache.internalPage("alice", 0, 10, () -> {
            calls.incrementAndGet();
            return documents.subList(0, 10);
        });
        assertEquals(1, calls.get());
        assertEquals(1, cache.internalPage("bob", 0, 10, () -> fail("other user cache lost"))
                .totalElements());
    }

    /** Verifica que uma página gravada durante atualização concorrente é descartada e refeita. */
    @Test
    void aPageWrittenDuringConcurrentUpdateIsDiscardedAndRetried() {
        // O mock altera a revisão durante a primeira gravação, reproduzindo uma corrida.
        AtomicBoolean first = new AtomicBoolean(true);
        when(redis.execute(any(RedisScript.class), anyList(), any(), any(), any())).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(1);
            entries.computeIfAbsent(keys.get(0), key -> new ConcurrentHashMap<>())
                    .put(invocation.getArgument(2), invocation.getArgument(3));
            if (first.getAndSet(false)) documents.get(0).setCacheRevision("updated-revision");
            return 1L;
        });
        // Confere que a leitura foi repetida e somente a entrada atual permaneceu.
        AtomicInteger calls = new AtomicInteger();
        cache.internalPage("alice", 0, 10, () -> {
            calls.incrementAndGet();
            return documents.subList(0, 10);
        });
        assertEquals(2, calls.get());
        assertEquals(1, entries.size());
    }

    /** Verifica paginação fixa, ordenação, metadados e auditoria inclusive em acertos de cache. */
    @Test
    void serviceUsesFixedPageSizeStableSortMetadataAndAuditsCacheHits() {
        // O repositório simulado valida a paginação recebida e devolve o recorte solicitado.
        AuditLogPublisher audit = mock(AuditLogPublisher.class);
        when(repository.findAllByUserId(eq("alice"), any(Pageable.class))).thenAnswer(invocation -> {
            Pageable page = invocation.getArgument(1);
            assertEquals(10, page.getPageSize());
            assertEquals(Sort.Direction.DESC, page.getSort().getOrderFor("timestamp").getDirection());
            assertEquals(Sort.Direction.DESC, page.getSort().getOrderFor("id").getDirection());
            return documents.subList((int) page.getOffset(), Math.min((int) page.getOffset() + 10, documents.size()));
        });
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class), cipher, audit,
                mock(ActivityEventPublisher.class), repository, cache, mock(ExternalActivityClient.class), mock(com.exemple.activity.service.OperationTrackingService.class));
        // A segunda chamada usa cache, mas ambas devem gerar auditoria.
        ActivityListResponse response = service.listAllActivitiesInternal("alice", "GET /activities/all", 2);
        assertEquals(1, response.totalActivities());
        assertEquals(21, response.totalElements());
        assertEquals(3, response.totalPages());
        assertEquals(10, response.size());
        assertEquals("private title", response.activities().get(0).getTitle());
        assertEquals("private title", service.listAllActivitiesInternal("alice", "GET /activities/all", 2)
                .activities().get(0).getTitle());
        verify(repository, times(1)).findAllByUserId(eq("alice"), any(Pageable.class));
        verify(audit, times(2)).publishSuccess("alice", "GET /activities/all", 1, null);
    }

    /** Cria uma atividade de exemplo com revisão e dados previsíveis. */
    private Activity activity(String id, String user, String revision) {
        Activity result = new Activity();
        result.setId(id);
        result.setUserId(user);
        result.setCacheRevision(revision);
        result.setTitle("private title");
        result.setTimestamp(Instant.parse("2026-01-02T03:04:05Z"));
        return result;
    }
}
