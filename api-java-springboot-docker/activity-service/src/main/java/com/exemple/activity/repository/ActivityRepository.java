package com.exemple.activity.repository;

import com.exemple.activity.model.Activity;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ActivityRepository extends MongoRepository<Activity, String> {
    List<Activity> findAllByUserId(String userId, Pageable pageable);

    Optional<Activity> findByIdAndUserId(String id, String userId);

    @Query(value = "{ '_id': ?0, 'userId': ?1 }", fields = "{ '_id': 1, 'cacheRevision': 1 }")
    Optional<Activity> findCacheRevisionByIdAndUserId(String id, String userId);

    @Query(value = "{ 'userId': ?0 }", fields = "{ '_id': 1, 'cacheRevision': 1 }")
    List<Activity> findCacheRevisionsByUserId(String userId, Sort sort);
}
