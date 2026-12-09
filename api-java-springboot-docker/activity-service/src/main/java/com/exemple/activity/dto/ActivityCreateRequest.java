package com.exemple.activity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import io.swagger.v3.oas.annotations.media.Schema;
import org.hibernate.validator.constraints.CodePointLength;

/**
 * Dados validados para criação de atividade.
 * @param id identificador gerado pelo servidor; o valor enviado é ignorado
 * @param title título obrigatório, com 5 a 15 caracteres alfanuméricos ou espaços
 * @param completed estado obrigatório de conclusão
 */
public record ActivityCreateRequest(
        @Schema(description = "Gerado pelo servidor; valores enviados são ignorados", accessMode = Schema.AccessMode.READ_ONLY)
        String id, // Gerado pelo servidor; um ID informado pelo cliente é ignorado

        @NotBlank(message = "O título é obrigatório")
        @CodePointLength(min = 5, max = 15, message = "O título deve ter entre 5 e 15 caracteres")
        @Pattern(regexp = "[\\p{L}\\p{N} ]+", message = "O título deve conter apenas letras, números e espaços")
        @Schema(description = "Título com letras, números e espaços; são aceitas letras acentuadas",
                minLength = 5, maxLength = 15)
        String title,

        @NotNull(message = "O status 'completed' é obrigatório")
        Boolean completed
) {}
