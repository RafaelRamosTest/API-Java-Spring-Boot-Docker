package com.example.customer.exception;

/** Representa uma falha de negócio com código e status HTTP para a resposta da API. */
public class CustomerException extends RuntimeException {
    private final String code;
    private final int status;

    /** Guarda o código de negócio e o status correspondente. */
    public CustomerException(String code, int status) {
        this.code = code;
        this.status = status;
    }

    /** Retorna o código usado para identificar a falha na API. */
    public String code() {
        return code;
    }

    /** Retorna o status HTTP associado à falha. */
    public int status() {
        return status;
    }
}
