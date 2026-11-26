package com.exemple.activity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ActivityCreateRequest(
        String id, // Gerado pelo servidor; um ID informado pelo cliente é ignorado

        @NotBlank(message = "O título é obrigatório")
        @Size(min = 5, max = 250, message = "O título deve ter entre 5 e 250 caracteres")
        String title,

        @NotNull(message = "O status 'completed' é obrigatório")
        Boolean completed
) {}
