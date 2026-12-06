package com.exemple.activity.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Dados de escrita transportados no evento; campos desconhecidos são ignorados
 * na leitura e valores nulos são omitidos na serialização JSON.
 * @param title título em texto, quando presente
 * @param encryptedTitle título criptografado, quando presente
 * @param completed estado de conclusão
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ActivityWritePayload(String title, String encryptedTitle, Boolean completed) {
}
