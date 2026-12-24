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

/** Agrupa formatos de entrada HTTP e payloads das operações assíncronas de clientes. */
public final class CustomerRequests {
    /** Impede instanciar uma classe usada apenas para organizar os contratos. */
    private CustomerRequests() {
    }

    /** Valida a entrada de cadastro, sem receber status ou ID definidos pelo servidor. */
    public record CreateInput(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @Pattern(regexp = "[0-9]{11}") String cpf,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotNull CustomerSex sexo) {
        /** Converte a entrada validada para o formato persistido da operação. */
        public Create toOperation() {
            return new Create(nome, cpf, dataNascimento, telefone, sexo.value());
        }
    }

    /** Valida os campos editáveis recebidos pela API, incluindo o status. */
    public record UpdateInput(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotNull CustomerSex sexo,
            @NotNull CustomerStatus status) {
        /** Converte a entrada validada para o formato persistido da operação. */
        public Update toOperation() {
            return new Update(nome, dataNascimento, telefone, sexo.value(), status);
        }
    }

    /** Mantém o formato de criação usado nas operações pendentes, inclusive valores legados de sexo. */
    public record Create(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @Pattern(regexp = "[0-9]{11}") String cpf,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotBlank @Size(max = 9) String sexo) {
    }

    /** Mantém o formato de alteração usado nas operações pendentes. */
    public record Update(
            @NotBlank @Size(max = 50) String nome,
            @NotNull @JsonFormat(pattern = "dd/MM/yyyy") @JsonDeserialize(using = StrictDateDeserializer.class) LocalDate dataNascimento,
            @NotNull @Pattern(regexp = "[0-9]{11}") String telefone,
            @NotBlank @Size(max = 9) String sexo,
            @NotNull CustomerStatus status) {
    }

    /** Transporta e valida o CPF usado na consulta. */
    public record Lookup(@NotNull @Pattern(regexp = "[0-9]{11}") String cpf) {
    }
}
