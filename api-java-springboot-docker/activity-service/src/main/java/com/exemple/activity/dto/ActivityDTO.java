package com.exemple.activity.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * DTO com identificador, nome e descrição de uma atividade.
 * Lombok gera os acessores, métodos utilitários e construtores declarados pelas anotações.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ActivityDTO {
    private String id;
    private String name;
    private String description;
}
