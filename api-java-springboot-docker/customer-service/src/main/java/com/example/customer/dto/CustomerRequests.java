package com.example.customer.dto;

import com.example.customer.model.CustomerStatus;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public final class CustomerRequests {
    private CustomerRequests() {
    }

    public record Create(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @Pattern(regexp = "[0-9]{11}") String cpf,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotBlank @Size(max = 9) String sexo) {
    }

    public record Update(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotBlank @Size(max = 9) String sexo,
            @NotNull CustomerStatus status) {
    }

    public record Lookup(@NotNull @Pattern(regexp = "[0-9]{11}") String cpf) {
    }
}
