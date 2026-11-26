package com.exemple.activity.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ActivityResponseInternal {
    private String id;
    private String title;
    private boolean completed;
    Instant createDate;
    Instant updateDate;
}

/*
@Data: Substituiu todos os getters, setters, toString(), equals() e hashCode().

@NoArgsConstructor: Cria o construtor padrão sem argumentos (public ActivityCreateRequest() {}), necessário para frameworks como Jackson (serialização JSON) e Spring.

@AllArgsConstructor: Cria o construtor com todos os parâmetros que você tinha definido manualmente.

@Builder: implementa o padrão Builder, permitindo construir objetos de forma fluida.
*/
