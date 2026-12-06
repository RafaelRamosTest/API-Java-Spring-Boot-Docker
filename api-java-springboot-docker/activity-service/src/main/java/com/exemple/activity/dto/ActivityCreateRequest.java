package com.exemple.activity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Dados validados para criação de atividade.
 * @param id identificador gerado pelo servidor; o valor enviado é ignorado
 * @param title título obrigatório, com 5 a 250 caracteres
 * @param completed estado obrigatório de conclusão
 */
public record ActivityCreateRequest(
        @Schema(description = "Gerado pelo servidor; valores enviados são ignorados", accessMode = Schema.AccessMode.READ_ONLY)
        String id, // Gerado pelo servidor; um ID informado pelo cliente é ignorado

        @NotBlank(message = "O título é obrigatório")
        @Size(min = 5, max = 250, message = "O título deve ter entre 5 e 250 caracteres")
        String title,

        @NotNull(message = "O status 'completed' é obrigatório")
        Boolean completed
) {}
