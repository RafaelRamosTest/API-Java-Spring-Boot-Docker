package com.example.customer.dto;

import com.example.customer.model.CustomerStatus;
import com.example.customer.model.CustomerSex;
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

    public record CreateInput(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @Pattern(regexp = "[0-9]{11}") String cpf,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotNull CustomerSex sexo) {
        public Create toOperation() {
            return new Create(nome, cpf, dataNascimento, telefone, sexo.value());
        }
    }

    public record UpdateInput(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotNull CustomerSex sexo,
            @NotNull CustomerStatus status) {
        public Update toOperation() {
            return new Update(nome, dataNascimento, telefone, sexo.value(), status);
        }
    }

    // Pending operations retain their original string payload, including legacy values.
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
