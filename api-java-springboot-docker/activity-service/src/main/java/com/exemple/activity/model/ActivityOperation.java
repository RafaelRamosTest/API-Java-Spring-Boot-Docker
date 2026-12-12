package com.exemple.activity.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import java.time.Instant;

@Document("activity_operations")
public record ActivityOperation(@Id String operationId, String userId, String activityId,
                                String type, Status status, Instant createdAt, Instant updatedAt) {
    public enum Status { PENDING, COMPLETED, FAILED, UNCERTAIN, PROCESSING_FAILED }
}
