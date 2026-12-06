package com.exemple.activity.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * DTO de resposta de atividade externa; campos nulos são omitidos no JSON.
 * Lombok gera acessores, métodos utilitários, construtores e builder.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ActivityResponseExternal {
    private String id;
    private String title;
    private String dueDate;
    private boolean completed;
    //Instant createDate;
    //Instant updateDate;
}
