package com.exemple.activity.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;
import lombok.Data;
import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

import java.time.Instant;

/**
 * Documento da coleção MongoDB {@code activities}, com dados da atividade,
 * proprietário, datas e revisão de cache. O Spring Data identifica o ID e
 * declara um índice descendente por timestamp; Lombok gera os acessores e
 * métodos utilitários.
 */
@Document(collection = "activities")
@Data
@CompoundIndex(name = "idx_timestamp_desc", def = "{'timestamp': -1}")
public class Activity {
    @Id
    @Field(targetType = FieldType.STRING)
    private String id;
    private String title;
    private String encryptedTitle;
    private Boolean completed;
    private String eventType;
    private String userId;
    private Instant timestamp;
    private Instant timestampUpdate;
    private String cacheRevision;
}
