package com.exemple.activity.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Documento MongoDB de auditoria de operações e consultas de atividades.
 * O Jackson omite valores nulos e ignora propriedades desconhecidas; Lombok
 * gera acessores, métodos utilitários, construtores e builder.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Document(collection = "activity_logs")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class ActivityLog {

    @Id
    private String id;
    private String activityId;       // ID da atividade associada, quando disponível
    private String eventType;        // Tipo da operação, por exemplo "CREATE" ou "READ"
    private String userId;           // Quem executou a requisição
    private Instant timestamp;       // Data/Hora da operação
    private String route;            // Endpoint/Rota acessada

    // 🔴 Status e Erro
    private Integer statusCode;      // Código HTTP (ex: 201, 400, 500)
    private String status;           // "ACCEPTED", "SUCCESS" ou "ERROR"
    private String errorMessage;     // Detalhes da exceção em caso de falha

    private Integer totalRecordsConsulted; // Quantidade de registros (GET)
}
