package com.example.customer.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;

/** Define os valores de sexo aceitos pela API e sua representação textual. */
public enum CustomerSex {
    FEMININO("Feminino"),
    MASCULINO("Masculino");

    private final String value;

    /** Associa cada constante ao texto usado no contrato da API. */
    CustomerSex(String value) {
        this.value = value;
    }

    /** Retorna o texto contratado em vez do nome interno da constante. */
    @JsonValue
    public String value() {
        return value;
    }

    /** Aceita apenas os textos exatos previstos no contrato, rejeitando outros tipos e valores. */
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
