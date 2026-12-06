package com.exemple.activity.repository;

import com.exemple.activity.model.ActivityLog;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

/**
 * Repositório Spring Data MongoDB para logs de atividade, com operações
 * herdadas de {@link MongoRepository}.
 */
@Repository
public interface ActivityLogRepository extends MongoRepository<ActivityLog, String> {
}
