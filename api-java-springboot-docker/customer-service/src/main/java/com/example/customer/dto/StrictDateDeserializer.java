package com.example.customer.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;

/** Converte datas JSON no formato esperado, rejeitando datas inexistentes ou anos inválidos. */
class StrictDateDeserializer extends JsonDeserializer<LocalDate> {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("dd/MM/uuuu")
            .withResolverStyle(ResolverStyle.STRICT);

    /** Aceita apenas texto no formato dia/mês/ano para evitar conversões ambíguas. */
    @Override
    public LocalDate deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            throw JsonMappingException.from(parser, "Data invalida");
        }
        try {
            LocalDate date = LocalDate.parse(parser.getText(), FORMAT);
            if (date.getYear() < 1) {
                throw JsonMappingException.from(parser, "Data invalida");
            }
            return date;
        } catch (DateTimeParseException ex) {
            throw JsonMappingException.from(parser, "Data invalida");
        }
    }
}
