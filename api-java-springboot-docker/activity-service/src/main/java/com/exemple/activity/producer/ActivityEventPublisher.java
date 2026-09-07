package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.dto.ActivityEvent;
import org.springframework.stereotype.Component;

@Component
public class ActivityEventPublisher {

    private final ActivityProducer activityProducer;

    public ActivityEventPublisher(ActivityProducer activityProducer) {
        this.activityProducer = activityProducer;
    }

    public void publishCreate(String userId, ActivityCreateRequest request) {

        ActivityEvent domainEvent = ActivityEvent.builder()
                .id(request.id())
                .eventType(ActivityEvent.EventType.CREATE)
                .userId(userId)
                .payload(request)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.ATIVIDADES, domainEvent);
    }

    public void publishUpdate(String userId, String activityId, ActivityUpdateRequest request) {
        ActivityEvent domainEvent = ActivityEvent.builder()
                .id(activityId)
                .eventType(ActivityEvent.EventType.UPDATE)
                .userId(userId)
                .payload(request)
                .build();

        activityProducer.publishEvent(KafkaConfigEnum.ATIVIDADES, domainEvent);
    }
}
