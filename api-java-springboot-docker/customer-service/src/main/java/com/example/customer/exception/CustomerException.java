package com.example.customer.exception;

public class CustomerException extends RuntimeException {
    private final String code;
    private final int status;

    public CustomerException(String code, int status) {
        this.code = code;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public int status() {
        return status;
    }
}
