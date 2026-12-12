package com.exemple.activity.producer;

import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.dto.ActivityWritePayload;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.enums.KafkaConfigEnum;
import com.exemple.activity.dto.ActivityEvent;
import org.springframework.stereotype.Component;

/** Constrói eventos de escrita com títulos cifrados para o tópico de atividades. */
@Component
public class ActivityEventPublisher {

    private final ActivityProducer activityProducer;
    private final ActivityTitleCipher titleCipher;

    /** Recebe o produtor Kafka e o componente de proteção dos títulos. */
    public ActivityEventPublisher(ActivityProducer activityProducer, ActivityTitleCipher titleCipher) {
        this.activityProducer = activityProducer;
        this.titleCipher = titleCipher;
    }

    /** Publica um evento de criação com o título vinculado ao ID e ao usuário. */
    public void publishCreate(String userId, ActivityCreateRequest request, String operationId) {

        // Cifra o título antes de montar o payload, vinculando-o ao ID da atividade e ao usuário.
        ActivityEvent domainEvent = ActivityEvent.builder()
                .id(request.id())
                .operationId(operationId)
                .eventType(ActivityEvent.EventType.CREATE)
                .userId(userId)
                .payload(new ActivityWritePayload(null,
                        titleCipher.encrypt(request.title(), request.id(), userId), request.completed()))
                .build();

        // Publica o envelope no tópico de atividades para processamento assíncrono.
        activityProducer.publishEvent(KafkaConfigEnum.ATIVIDADES, domainEvent);
    }

    /** Publica um evento de atualização com o título protegido quando informado. */
    public void publishUpdate(String userId, String activityId, ActivityUpdateRequest request, String operationId) {
        // Um título informado é protegido antes de entrar no Kafka; null permanece null.
        ActivityEvent domainEvent = ActivityEvent.builder()
                .id(activityId)
                .operationId(operationId)
                .eventType(ActivityEvent.EventType.UPDATE)
                .userId(userId)
                .payload(new ActivityWritePayload(null,
                        titleCipher.encrypt(request.getTitle(), activityId, userId), request.getCompleted()))
                .build();

        // O consumidor usa o tipo UPDATE e os identificadores para localizar a atividade.
        activityProducer.publishEvent(KafkaConfigEnum.ATIVIDADES, domainEvent);
    }
}
