package com.example.customer.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** Representa os dados persistidos e retornados de um cliente, incluindo data de criação e status. */
public record Customer(long id, String nome, String cpf,
                @JsonFormat(pattern = "dd/MM/yyyy") LocalDate dataNascimento,
                String telefone, String sexo, CustomerStatus status, OffsetDateTime dataCriacao) {
}
