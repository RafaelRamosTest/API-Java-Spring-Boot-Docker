package com.exemple.activity.exception;

public class ResourceNotFoundException extends RuntimeException {
    public ResourceNotFoundException() {
        super("Atividade não encontrada");
    }
}
