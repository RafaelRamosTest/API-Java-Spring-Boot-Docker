package com.exemple.activity.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.validator.constraints.CodePointLength;

/**
 * Dados de atualização; o título deve ter de 5 a 15 letras, números ou espaços.
 * Lombok gera acessores, métodos utilitários e construtores; o Jackson omite
 * campos nulos na serialização.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ActivityUpdateRequest {
    @NotBlank(message = "O título não pode conter apenas espaços em branco")
    @CodePointLength(min = 5, max = 15, message = "O título deve ter entre 5 e 15 caracteres")
    @Pattern(regexp = "[\\p{L}\\p{N} ]+", message = "O título deve conter apenas letras, números e espaços")
    @Schema(description = "Título com letras, números e espaços; são aceitas letras acentuadas",
            minLength = 5, maxLength = 15)
    private String title;
    private Boolean completed;
}