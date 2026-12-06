package com.exemple.activity.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * DTO que contém nome de usuário e senha.
 * Lombok gera acessores, métodos utilitários e construtores.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TokenRequest {
    private String username;
    private String password;
}
