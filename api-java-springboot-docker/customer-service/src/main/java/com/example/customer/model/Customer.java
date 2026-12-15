package com.example.customer.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDate;
import java.time.OffsetDateTime;

public record Customer(long id, String nome, String cpf,
                @JsonFormat(pattern = "dd/MM/yyyy") LocalDate dataNascimento,
                String telefone, String sexo, CustomerStatus status, OffsetDateTime dataCriacao) {
}
