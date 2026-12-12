package com.exemple.activity.dto;

/**
 * Resposta de uma operação de escrita encaminhada.
 * @param id identificador da atividade
 * @param message mensagem sobre o andamento da operação
 */
public record ActivityOperationResponse(String id, String message, String operationId) {
}
