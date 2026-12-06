package com.exemple.activity.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Dados de atualização; o título deve ser não vazio e ter de 5 a 250 caracteres.
 * Lombok gera acessores, métodos utilitários e construtores; o Jackson omite
 * campos nulos na serialização.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ActivityUpdateRequest {
    @NotBlank(message = "O título não pode conter apenas espaços em branco")
    @Size(min = 5, max = 250, message = "O título deve ter entre 5 e 250 caracteres")
    private String title;
    private Boolean completed;
}