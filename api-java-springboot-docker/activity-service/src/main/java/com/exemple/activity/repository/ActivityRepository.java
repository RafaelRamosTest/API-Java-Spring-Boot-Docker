package com.exemple.activity.repository;

import com.exemple.activity.model.Activity;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Repositório Spring Data MongoDB para consultas a atividades por proprietário.
 * Também disponibiliza as operações herdadas de {@link MongoRepository}.
 */
@Repository
public interface ActivityRepository extends MongoRepository<Activity, String> {
    /** Busca o primeiro lote de títulos persistidos, incluindo documentos legados. */
    @Query(value = "{}", fields = "{ '_id': 1, 'userId': 1, 'title': 1, 'encryptedTitle': 1 }")
    List<Activity> findTitleCandidates(Pageable pageable);

    /** Continua a busca de títulos após o último ID do lote anterior. */
    @Query(value = "{ '_id': { '$gt': ?0 } }", fields = "{ '_id': 1, 'userId': 1, 'title': 1, 'encryptedTitle': 1 }")
    List<Activity> findTitleCandidatesAfter(String id, Pageable pageable);

    /**
     * Busca as atividades de um usuário com paginação e ordenação informadas.
     * @param userId identificador do proprietário
     * @param pageable configuração de página e ordenação
     * @return atividades da página
     */
    List<Activity> findAllByUserId(String userId, Pageable pageable);

    /**
     * Busca uma atividade somente se ela pertencer ao usuário.
     * @param id identificador da atividade
     * @param userId identificador do proprietário
     * @return atividade encontrada ou um {@link Optional} vazio
     */
    Optional<Activity> findByIdAndUserId(String id, String userId);

    /**
     * Busca apenas o ID e a revisão de cache de uma atividade do usuário.
     * @param id identificador da atividade
     * @param userId identificador do proprietário
     * @return documento projetado ou um {@link Optional} vazio
     */
    @Query(value = "{ '_id': ?0, 'userId': ?1 }", fields = "{ '_id': 1, 'cacheRevision': 1 }")
    Optional<Activity> findCacheRevisionByIdAndUserId(String id, String userId);

    /**
     * Busca IDs e revisões de cache das atividades do usuário, na ordem solicitada.
     * @param userId identificador do proprietário
     * @param sort ordenação da consulta
     * @return documentos projetados contendo ID e revisão de cache
     */
    @Query(value = "{ 'userId': ?0 }", fields = "{ '_id': 1, 'cacheRevision': 1 }")
    List<Activity> findCacheRevisionsByUserId(String userId, Sort sort);
}
