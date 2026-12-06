package com.exemple.activity.dto;

import java.util.List;

/**
 * Resposta de uma página de atividades internas.
 * @param totalActivities quantidade de atividades na página
 * @param activities atividades da página
 * @param page índice da página, começando em zero
 * @param size tamanho solicitado para a página
 * @param totalPages quantidade total de páginas
 * @param totalElements quantidade total de atividades
 */
public record ActivityListResponse(int totalActivities, List<ActivityResponseInternal> activities,
                                   int page, int size, int totalPages, long totalElements) {}
