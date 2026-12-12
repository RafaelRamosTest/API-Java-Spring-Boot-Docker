package com.exemple.activity.crypto;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.consumer.ActivityConsumer;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.repository.ActivityLogRepository;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.service.ActivityKafkaPersistenceService;
import com.exemple.activity.service.ActivityService;
import com.exemple.activity.service.ExternalActivityClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort;
import org.springframework.web.server.ResponseStatusException;

import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Testa a criptografia de títulos nos fluxos de publicação, consumo, persistência e leitura. */
class ActivityTitleEncryptionTest {

    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ActivityMapper mapper = Mappers.getMapper(ActivityMapper.class);
    private final ActivityProducer producer = mock(ActivityProducer.class);
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final org.springframework.data.mongodb.core.MongoTemplate mongo = mock(org.springframework.data.mongodb.core.MongoTemplate.class);
    private final ActivityEventPublisher publisher = new ActivityEventPublisher(producer, cipher);
    private final ActivityCache cache = new ActivityCache(
            mock(org.springframework.data.redis.core.StringRedisTemplate.class, invocation -> {
                throw new org.springframework.dao.DataAccessResourceFailureException("Redis unavailable");
            }),
                    new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()),
                    repository, cipher);
    private final ActivityService service = new ActivityService(mapper, cipher, mock(AuditLogPublisher.class),
            publisher, repository, cache, mock(ExternalActivityClient.class), mock(com.exemple.activity.service.OperationTrackingService.class));
    private final ActivityKafkaPersistenceService persistence = new ActivityKafkaPersistenceService(
            mapper, cipher, repository, mock(ActivityLogRepository.class), cache, mongo);
    private final ObjectMapper json = new ObjectMapper();
    private final ActivityConsumer consumer = new ActivityConsumer(json, persistence, mapper, mock(com.exemple.activity.service.OperationTrackingService.class));

    @org.junit.jupiter.api.BeforeEach
    void configureMongo() {
        when(mongo.updateFirst(any(), any(), eq(Activity.class))).thenReturn(com.mongodb.client.result.UpdateResult.acknowledged(1, 1L, null));
    }

    /** Verifica criptografia na criação e acesso ao título apenas em leituras autorizadas. */
    @Test
    void encryptsCreateBeforePublishingAndReturnsTitleOnlyOnAuthorizedReads() throws Exception {
        // Publica a criação e inspeciona o JSON para garantir que o título não saiu em texto aberto.
        com.exemple.activity.dto.ActivityOperationResponse created = service.createActivity(
                new ActivityCreateRequest(null, "título particular", true), "user", "POST /activities/create");
        ArgumentCaptor<ActivityEvent> event = ArgumentCaptor.forClass(ActivityEvent.class);
        verify(producer).publishEvent(eq(KafkaConfigEnum.ATIVIDADES), event.capture());
        String message = json.writeValueAsString(event.getValue());
        assertFalse(message.contains("título particular"));
        assertFalse(json.readTree(message).get("payload").has("title"));
        when(repository.findById(created.id())).thenReturn(Optional.empty());

        // Consome o evento e captura o documento persistido pelo repositório simulado.
        consumer.consumeActivities(message);
        ArgumentCaptor<Activity> persisted = ArgumentCaptor.forClass(Activity.class);
        verify(repository).insert(persisted.capture());
        Activity saved = persisted.getValue();
        assertNull(saved.getTitle());
        assertNotNull(saved.getEncryptedTitle());
        assertFalse(saved.getEncryptedTitle().contains("título particular"));
        // Leituras do dono revelam o título; outro usuário não consegue acessá-lo ou decifrá-lo.
        when(repository.findByIdAndUserId(created.id(), "user")).thenReturn(Optional.of(saved));
        when(repository.findCacheRevisionByIdAndUserId(created.id(), "user")).thenReturn(Optional.of(saved));
        when(repository.findCacheRevisionsByUserId(eq("user"), any(Sort.class))).thenReturn(List.of(saved));
        when(repository.findAllByUserId(eq("user"), any(org.springframework.data.domain.Pageable.class))).thenReturn(List.of(saved));
        assertEquals("título particular", service.getActivityById(created.id(), "user", "GET").getTitle());
        assertEquals("título particular",
                service.listAllActivitiesInternal("user", "GET", 0).activities().get(0).getTitle());
        assertThrows(ResourceNotFoundException.class,
                () -> service.getActivityById(created.id(), "other-user", "GET"));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(saved.getEncryptedTitle(), created.id(), "other-user"));
    }

    /** Verifica atualizações criptografadas, migração de dados legados e atualizações parciais. */
    @Test
    void encryptsUpdatesAndLegacyRecordsWithoutChangingPartialUpdateBehavior() throws Exception {
        // Começa com um documento legado em texto aberto e configura sua busca.
        Activity legacy = new Activity();
        legacy.setId("activity-1");
        legacy.setUserId("user");
        legacy.setTitle("old title");
        legacy.setCompleted(false);
        when(repository.findByIdAndUserId("activity-1", "user")).thenReturn(Optional.of(legacy));
        when(repository.findCacheRevisionByIdAndUserId("activity-1", "user")).thenReturn(Optional.of(legacy));
        assertEquals("old title", service.getActivityById("activity-1", "user", "GET").getTitle());

        // A atualização trafega cifrada e o consumidor remove o título antigo em texto aberto.
        service.updateActivity("activity-1", new ActivityUpdateRequest("new private title", true), "user", "PUT");
        ArgumentCaptor<ActivityEvent> events = ArgumentCaptor.forClass(ActivityEvent.class);
        verify(producer).publishEvent(eq(KafkaConfigEnum.ATIVIDADES), events.capture());
        String message = json.writeValueAsString(events.getValue());
        assertFalse(message.contains("new private title"));
        consumer.consumeActivities(message);
        assertNull(legacy.getTitle());
        assertEquals("new private title", cipher.decrypt(legacy.getEncryptedTitle(), "activity-1", "user"));
        assertTrue(legacy.getCompleted());

        // Sem novo título, a atualização parcial preserva o valor cifrado existente.
        service.updateActivity("activity-1", new ActivityUpdateRequest(null, false), "user", "PUT");
        verify(producer, times(2)).publishEvent(eq(KafkaConfigEnum.ATIVIDADES), events.capture());
        String partialMessage = json.writeValueAsString(events.getAllValues().get(2));
        consumer.consumeActivities(partialMessage);
        assertEquals("new private title", service.getActivityById("activity-1", "user", "GET").getTitle());
        assertFalse(legacy.getCompleted());

        // Atualizar outro campo de um registro legado também deve migrar seu título.
        Activity old = new Activity();
        old.setId("old");
        old.setUserId("user");
        old.setTitle("legacy");
        when(repository.findByIdAndUserId("old", "user")).thenReturn(Optional.of(old));
        when(repository.findCacheRevisionByIdAndUserId("old", "user")).thenReturn(Optional.of(old));
        persistence.updateActivityKafka(ActivityEvent.builder().id("old").userId("user")
                .eventType(ActivityEvent.EventType.UPDATE).build(), new ActivityWritePayload(null, null, true));
        assertNull(old.getTitle());
        assertEquals("legacy", cipher.decrypt(old.getEncryptedTitle(), "old", "user"));
    }

    /** Verifica criptografia de evento legado e rejeição de dados, versões ou chaves inválidos. */
    @Test
    void encryptsLegacyKafkaEventsAndRejectsTampering() throws Exception {
        // O consumidor aceita evento antigo em texto aberto, mas persiste o título cifrado.
        String legacy = """
                {"eventType":"CREATE","id":"legacy-id","userId":"user",
                 "payload":{"id":"legacy-id","title":"legacy private","completed":true}}
                """;
        when(repository.findById("legacy-id")).thenReturn(Optional.empty());
        consumer.consumeActivities(legacy);
        ArgumentCaptor<Activity> persisted = ArgumentCaptor.forClass(Activity.class);
        verify(repository).insert(persisted.capture());
        Activity saved = persisted.getValue();
        assertNull(saved.getTitle());
        assertEquals("legacy private", cipher.decrypt(saved.getEncryptedTitle(), "legacy-id", "user"));

        // Exercita adulteração, chave incorreta, versões inválidas e aleatoriedade da cifra.
        String corrupted = saved.getEncryptedTitle().substring(0, saved.getEncryptedTitle().length() - 4) + "AAAA";
        assertThrows(RuntimeException.class, () -> cipher.decrypt(corrupted, "legacy-id", "user"));
        ActivityTitleCipher wrongKey = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[] {
                1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
        }));
        assertThrows(IllegalStateException.class,
                () -> wrongKey.decrypt(saved.getEncryptedTitle(), "legacy-id", "user"));
        assertThrows(IllegalArgumentException.class, () -> cipher.decrypt("v2:unknown", "legacy-id", "user"));
        assertThrows(IllegalArgumentException.class, () -> new ActivityTitleCipher("not-base64"));
        assertThrows(IllegalArgumentException.class, () -> new ActivityTitleCipher("dG9vIHNob3J0"));
        assertNotEquals(cipher.encrypt("same", "id", "user"), cipher.encrypt("same", "id", "user"));
    }

    /** Verifica atualização legada e rejeição de texto cifrado adulterado sem nova gravação. */
    @Test
    void consumesLegacyUpdateAndRejectsTamperedCiphertextWithoutSaving() {
        // Primeiro migra uma atualização legada e verifica o documento salvo.
        Activity existing = new Activity();
        existing.setId("activity-1");
        existing.setUserId("user");
        existing.setTitle("old");
        when(repository.findByIdAndUserId("activity-1", "user")).thenReturn(Optional.of(existing));
        consumer.consumeActivities("""
                {"eventType":"UPDATE","id":"activity-1","userId":"user",
                 "payload":{"title":"legacy update","completed":true}}
                """);
        assertNull(existing.getTitle());
        assertEquals("legacy update", cipher.decrypt(existing.getEncryptedTitle(), "activity-1", "user"));
        verify(mongo).updateFirst(any(), any(), eq(Activity.class));

        // Uma cifra adulterada não pode causar nova gravação nem modificar o estado anterior.
        assertThrows(RuntimeException.class, () -> consumer.consumeActivities("""
                {"eventType":"UPDATE","id":"activity-1","userId":"user",
                 "payload":{"encryptedTitle":"v1:AAAA","completed":false}}
                """));
        verify(mongo, times(1)).updateFirst(any(), any(), eq(Activity.class));
        assertTrue(existing.getCompleted());
    }
}
