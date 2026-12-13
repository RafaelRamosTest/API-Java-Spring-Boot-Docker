package com.example.customer;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

final class CustomerRequests {
    private CustomerRequests() {
    }

    record Create(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @Pattern(regexp = "[0-9]{11}") String cpf,
            @NotNull @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotBlank @Size(max = 9) String sexo) {
    }

    record Update(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotBlank @Size(max = 9) String sexo,
            @NotNull CustomerStatus status) {
    }

    record Lookup(@NotNull @Pattern(regexp = "[0-9]{11}") String cpf) {
    }
}
