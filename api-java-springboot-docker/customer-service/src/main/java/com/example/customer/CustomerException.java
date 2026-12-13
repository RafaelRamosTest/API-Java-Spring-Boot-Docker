package com.example.customer;

class CustomerException extends RuntimeException {
    private final String code;
    private final int status;

    CustomerException(String code, int status) {
        this.code = code;
        this.status = status;
    }

    String code() {
        return code;
    }

    int status() {
        return status;
    }
}
