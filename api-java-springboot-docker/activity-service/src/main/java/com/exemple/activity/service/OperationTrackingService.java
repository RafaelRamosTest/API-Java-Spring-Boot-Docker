package com.exemple.activity.service;

import com.exemple.activity.dto.ActivityEvent;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.model.ActivityOperation;
import com.exemple.activity.model.ActivityOperation.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.UUID;

@Service
public class OperationTrackingService {
    private static final Logger log = LoggerFactory.getLogger(OperationTrackingService.class);
    private final MongoTemplate mongo;

    public OperationTrackingService(MongoTemplate mongo) { this.mongo = mongo; }

    public String create(String userId, String activityId, ActivityEvent.EventType type) {
        requireUser(userId);
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now();
        mongo.insert(new ActivityOperation(id, userId, activityId, type.name(), Status.PENDING, now, now));
        return id;
    }

    public ActivityOperation find(String id, String userId) {
        requireUser(userId);
        ActivityOperation result = mongo.findOne(Query.query(Criteria.where("_id").is(id).and("userId").is(userId)),
                ActivityOperation.class);
        if (result == null) throw new ResourceNotFoundException();
        return result;
    }

    public void verify(ActivityEvent event) {
        if (event.getOperationId() == null) return;
        if (event.getOperationId().isBlank()) throw new IllegalArgumentException("operationId inválido");
        ActivityOperation op = find(event.getOperationId(), event.getUserId());
        if (!op.activityId().equals(event.getId()) || !op.type().equals(event.getEventType().name())) {
            throw new IllegalArgumentException("Evento não corresponde à operação");
        }
        if (op.status() == Status.FAILED) {
            throw new IllegalArgumentException("Operação finalizada não pode ser executada");
        }
    }

    private void requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new org.springframework.security.access.AccessDeniedException("Subject obrigatório");
        }
    }

    public void complete(ActivityEvent event) { transition(event, Status.COMPLETED); }
    public void uncertain(ActivityEvent event) { transition(event, Status.UNCERTAIN); }
    public void processingFailed(ActivityEvent event) { transition(event, Status.PROCESSING_FAILED); }

    private void transition(ActivityEvent event, Status target) {
        if (event.getOperationId() == null) return;
        try {
            var allowed = target == Status.COMPLETED
                    ? java.util.List.of(Status.PENDING, Status.UNCERTAIN, Status.PROCESSING_FAILED)
                    : java.util.List.of(Status.PENDING, Status.UNCERTAIN);
            Query query = Query.query(Criteria.where("_id").is(event.getOperationId())
                    .and("userId").is(event.getUserId()).and("activityId").is(event.getId())
                    .and("type").is(event.getEventType().name())
                    .and("status").in(allowed));
            var result = mongo.updateFirst(query, new Update().set("status", target).set("updatedAt", Instant.now()),
                    ActivityOperation.class);
            if (result.getMatchedCount() == 0) {
                ActivityOperation current = find(event.getOperationId(), event.getUserId());
                if (!current.activityId().equals(event.getId())
                        || !current.type().equals(event.getEventType().name())
                        || (current.status() != Status.COMPLETED && current.status() != Status.FAILED
                        && !(target != Status.COMPLETED && current.status() == Status.PROCESSING_FAILED))) {
                    throw new IllegalStateException("Transição de operação não aplicada");
                }
            }
        } catch (RuntimeException e) {
            log.atError().addKeyValue("operationId", event.getOperationId()).setCause(e)
                    .log("Failed to persist operation status");
            throw e;
        }
    }
}
