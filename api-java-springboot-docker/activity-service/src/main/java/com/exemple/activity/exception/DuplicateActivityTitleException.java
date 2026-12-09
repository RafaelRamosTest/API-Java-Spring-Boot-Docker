package com.exemple.activity.exception;

/** Indica que o título já pertence a uma atividade persistida. */
public class DuplicateActivityTitleException extends RuntimeException {
    public DuplicateActivityTitleException() {
        super("Título de atividade já existente");
    }
}
