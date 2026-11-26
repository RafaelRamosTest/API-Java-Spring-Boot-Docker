package com.exemple.activity.repository;

import com.exemple.activity.model.Activity;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ActivityRepository extends MongoRepository<Activity, String> {
    List<Activity> findAllByUserId(String userId, Sort sort);

    Optional<Activity> findByIdAndUserId(String id, String userId);
}
