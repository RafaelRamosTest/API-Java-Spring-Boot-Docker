package com.exemple.activity.exception;

/** Indica que a atividade solicitada não foi encontrada. */
public class ResourceNotFoundException extends RuntimeException {
    /** Cria a exceção com a mensagem padrão de atividade não encontrada. */
    public ResourceNotFoundException() {
        super("Atividade não encontrada");
    }
}
