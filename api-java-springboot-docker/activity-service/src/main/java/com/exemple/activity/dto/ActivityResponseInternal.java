package com.exemple.activity.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * DTO de resposta de atividade interna, incluindo datas de criação e atualização.
 * O Jackson omite valores nulos; Lombok gera acessores, métodos utilitários,
 * construtores e builder.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ActivityResponseInternal {
    private String id;
    private String title;
    private boolean completed;
    Instant createDate;
    Instant updateDate;
}
