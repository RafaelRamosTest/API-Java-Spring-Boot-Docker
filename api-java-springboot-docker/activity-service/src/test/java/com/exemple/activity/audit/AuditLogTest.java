package com.exemple.activity.audit;

import com.exemple.activity.consumer.ActivityConsumer;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.exception.GlobalExceptionHandler;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.model.ActivityLog;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.producer.ActivityProducer;
import com.exemple.activity.repository.ActivityRepository;
import com.exemple.activity.service.ActivityKafkaPersistenceService;
import com.exemple.activity.service.ActivityService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerMapping;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AuditLogTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void publishesOnlyMetadataForReadsAndWrites() {
        ActivityProducer producer = mock(ActivityProducer.class);
        AuditLogPublisher publisher = new AuditLogPublisher(producer);

        publisher.publishSuccess("user", "GET /activities/{id}", 1, "activity-1");
        publisher.publishSuccess("user", "GET /activities", 30, null);
        publisher.publishAcceptedLogCreate("user", "POST /activities/create", "activity-1");
        publisher.publishAcceptedLogUpdate("user", "PUT /activities/update/{id}", "activity-1");
        publisher.publishErrorLogCreate(new RuntimeException("secret"), "user", "POST /activities/create", "activity-1");
        publisher.publishErrorLogUpdate(new RuntimeException("secret"), "user", "PUT /activities/update/{id}", "activity-1");
        publisher.publishHttpErrorLog(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "bad",
                null, "secret response".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8),
                "user", "GET /activities");

        ArgumentCaptor<ActivityEvent> events = ArgumentCaptor.forClass(ActivityEvent.class);
        verify(producer, times(7)).publishEvent(eq(KafkaConfigEnum.LOGS), events.capture());
        ActivityLog read = (ActivityLog) events.getAllValues().get(0).getPayload();
        assertEquals("activity-1", read.getActivityId());
        assertEquals(1, read.getTotalRecordsConsulted());
        assertEquals("GET /activities/{id}", read.getRoute());
        assertEquals("READ", read.getEventType());
        assertEquals("SUCCESS", read.getStatus());
        assertEquals(200, read.getStatusCode());
        assertEquals("user", read.getUserId());
        assertNotNull(read.getId());
        assertNotNull(read.getTimestamp());
        for (ActivityEvent event : events.getAllValues()) {
            JsonNode log = mapper.valueToTree(event.getPayload());
            assertFalse(log.has("payload"));
            assertFalse(log.has("activities"));
            assertFalse(log.has("activitiesInternal"));
            assertFalse(log.toString().contains("secret"));
        }
    }

    @Test
    void consumesLegacyLogsWithoutPersistingContentOrRawErrors() {
        ActivityKafkaPersistenceService persistence = mock(ActivityKafkaPersistenceService.class);
        ActivityMapper activityMapper = Mappers.getMapper(ActivityMapper.class);
        ActivityConsumer consumer = new ActivityConsumer(mapper, persistence, activityMapper);
        String message = """
                {"eventType":"READ","id":"log-1","userId":"user","payload":{
                  "id":"log-1","activityId":"activity-1","route":"GET /activities/activity-1",
                  "status":"ERROR","errorMessage":"secret error","payload":{"title":"secret"},
                  "activities":[{"title":"secret"}],"activitiesInternal":[{"title":"secret"}]
                }}
                """;

        consumer.consumeLog(message);

        ArgumentCaptor<ActivityLog> saved = ArgumentCaptor.forClass(ActivityLog.class);
        verify(persistence).saveLogKafka(saved.capture());
        ActivityLog log = saved.getValue();
        assertEquals("activity-1", log.getActivityId());
        assertEquals("GET /activities/{id}", log.getRoute());
        assertEquals("Falha na operação", log.getErrorMessage());
        assertFalse(mapper.valueToTree(log).toString().contains("secret"));
    }

    @Test
    void usesMatchedRouteAndDoesNotExposeUnknownPaths() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/activities/private-id");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/activities/{id}");
        assertEquals("GET /activities/{id}", AuditRoute.fromRequest(request));
        assertEquals("PUT /activities/update/{id}", AuditRoute.normalize("PUT /activities/update/private-id"));
        request.removeAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        assertEquals("GET [rota desconhecida]", AuditRoute.fromRequest(request));
    }

    @Test
    void serviceAuditsTheRequestedActivityIdWithoutChangingResponses() {
        ActivityRepository repository = mock(ActivityRepository.class);
        Activity activity = new Activity();
        activity.setId("activity-1");
        activity.setUserId("user");
        activity.setTitle("private title");
        activity.setCompleted(true);
        when(repository.findByIdAndUserId("activity-1", "user")).thenReturn(Optional.of(activity));
        when(repository.findCacheRevisionByIdAndUserId("activity-1", "user")).thenReturn(Optional.of(activity));
        AuditLogPublisher publisher = mock(AuditLogPublisher.class);
        ActivityService service = new ActivityService(Mappers.getMapper(ActivityMapper.class),
                new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32])), publisher,
                mock(ActivityEventPublisher.class), repository, new ActivityCache(
                        mock(org.springframework.data.redis.core.StringRedisTemplate.class, invocation -> {
                            throw new org.springframework.dao.DataAccessResourceFailureException("Redis unavailable");
                        }), mapper, repository,
                        new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]))),
                mock(com.exemple.activity.service.ExternalActivityClient.class));

        assertEquals("private title", service.getActivityById("activity-1", "user",
                "GET /activities/{id}").getTitle());
        verify(publisher).publishSuccess("user", "GET /activities/{id}", 1, "activity-1");

        ActivityCreateRequest created = service.createActivity(
                new ActivityCreateRequest(null, "private title", true), "user", "POST /activities/create");
        verify(publisher).publishAcceptedLogCreate("user", "POST /activities/create", created.id());
        ActivityUpdateRequest update = new ActivityUpdateRequest("private title", false);
        assertSame(update, service.updateActivity("activity-1", update, "user", "PUT /activities/update/{id}"));
        verify(publisher).publishAcceptedLogUpdate("user", "PUT /activities/update/{id}", "activity-1");
    }

    @Test
    void exceptionAuditDoesNotPublishExceptionDetails() throws Exception {
        ActivityProducer producer = mock(ActivityProducer.class);
        GlobalExceptionHandler handler = new GlobalExceptionHandler(producer, mapper);
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/activities/update/private-id");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/activities/update/{id}");
        handler.handleInternalServerErrorException(new RuntimeException("secret error"), request);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(producer).publishActivity(eq(KafkaConfigEnum.LOGS), message.capture());
        JsonNode payload = mapper.readTree(message.getValue()).get("payload");
        assertEquals("PUT /activities/update/{id}", payload.get("route").asText());
        assertEquals("Falha na operação", payload.get("errorMessage").asText());
        assertFalse(message.getValue().contains("secret"));
    }
}
