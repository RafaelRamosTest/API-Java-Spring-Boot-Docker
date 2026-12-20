package com.example.customer.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;

public enum CustomerSex {
    FEMININO("Feminino"),
    MASCULINO("Masculino");

    private final String value;

    CustomerSex(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static CustomerSex fromJson(JsonNode input) {
        if (input.isTextual()) {
            for (CustomerSex sex : values()) {
                if (sex.value.equals(input.textValue())) {
                    return sex;
                }
            }
        }
        throw new IllegalArgumentException("Invalid customer sex");
    }
}
