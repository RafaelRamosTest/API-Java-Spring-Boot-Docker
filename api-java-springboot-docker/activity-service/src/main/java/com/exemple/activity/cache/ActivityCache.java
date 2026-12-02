package com.exemple.activity.cache;

import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.model.Activity;
import com.exemple.activity.repository.ActivityRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

@Component
public class ActivityCache {
    private static final Logger log = LoggerFactory.getLogger(ActivityCache.class);
    private static final Duration TTL = Duration.ofHours(24);
    private static final TypeReference<List<Activity>> INTERNAL = new TypeReference<>() {};
    private static final TypeReference<List<ActivityResponseExternal>> EXTERNAL = new TypeReference<>() {};
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final ActivityRepository repository;
    private final ActivityTitleCipher cipher;

    public ActivityCache(StringRedisTemplate redis, ObjectMapper json, ActivityRepository repository,
                         ActivityTitleCipher cipher) {
        this.redis = redis;
        this.json = json;
        this.repository = repository;
        this.cipher = cipher;
    }

    public List<Activity> internal(String user, String kind, String id, Supplier<List<Activity>> source) {
        requireUser(user);
        String revision = revision(user);
        String key = key(user, kind, id, revision);
        List<Activity> cached = read(key, INTERNAL);
        if (cached != null) {
            try {
                for (Activity activity : cached) {
                    if (activity == null || !Objects.equals(user, activity.getUserId()) || activity.getTitle() != null
                            || ("id".equals(kind) && !Objects.equals(id, activity.getId()))) {
                        throw new IllegalArgumentException("Invalid cached activity");
                    }
                    if (activity.getEncryptedTitle() != null) {
                        cipher.decrypt(activity.getEncryptedTitle(), activity.getId(), user);
                    }
                }
                if (!"id".equals(kind) || cached.size() == 1) {
                    return cached;
                }
            } catch (IllegalArgumentException | IllegalStateException e) {
                log.warn("Invalid internal cache entry; consulting MongoDB ({})", e.getClass().getSimpleName());
            }
        }
        List<Activity> result = source.get();
        // A read started before a write must not populate that write's generation.
        if (revision.equals(revision(user)) && (!"id".equals(kind) || result.size() == 1)) {
            List<Activity> protectedActivities = new ArrayList<>();
            try {
                for (Activity activity : result) {
                    if (!Objects.equals(user, activity.getUserId())) {
                        throw new IllegalArgumentException("Activity owner mismatch");
                    }
                    Activity copy = new Activity();
                    copy.setId(activity.getId());
                    copy.setUserId(user);
                    copy.setCompleted(activity.getCompleted());
                    copy.setEventType(activity.getEventType());
                    copy.setTimestamp(activity.getTimestamp());
                    copy.setTimestampUpdate(activity.getTimestampUpdate());
                    copy.setCacheRevision(activity.getCacheRevision());
                    String title = activity.getEncryptedTitle();
                    if (title == null && activity.getTitle() != null) {
                        title = cipher.encrypt(activity.getTitle(), activity.getId(), user);
                    }
                    copy.setEncryptedTitle(title);
                    protectedActivities.add(copy);
                }
            } catch (IllegalArgumentException | IllegalStateException e) {
                log.warn("Could not protect activities for caching ({})", e.getClass().getSimpleName());
                return result;
            }
            write(key, protectedActivities);
        }
        return result;
    }

    public List<ActivityResponseExternal> external(String user, Supplier<List<ActivityResponseExternal>> source) {
        requireUser(user);
        String revision;
        try {
            revision = revision(user);
        } catch (DataAccessException e) {
            log.warn("MongoDB revision read failed; consulting external API without cache ({})",
                    e.getClass().getSimpleName());
            return source.get();
        }
        String key = key(user, "external", "", revision);
        List<ActivityResponseExternal> cached = read(key, EXTERNAL);
        if (cached != null) {
            try {
                return externalTitles(cached, user, false);
            } catch (IllegalArgumentException | IllegalStateException e) {
                log.warn("Invalid external cache entry; consulting API ({})", e.getClass().getSimpleName());
            }
        }
        List<ActivityResponseExternal> result = source.get();
        String currentRevision;
        try {
            currentRevision = revision(user);
        } catch (DataAccessException e) {
            log.warn("MongoDB revision recheck failed; skipping external cache write ({})",
                    e.getClass().getSimpleName());
            return result;
        }
        if (revision.equals(currentRevision)) {
            List<ActivityResponseExternal> protectedActivities;
            try {
                protectedActivities = externalTitles(result, user, true);
            } catch (IllegalArgumentException | IllegalStateException e) {
                log.warn("Could not protect external activities for caching ({})", e.getClass().getSimpleName());
                return result;
            }
            write(key, protectedActivities);
        }
        return result;
    }

    private List<ActivityResponseExternal> externalTitles(List<ActivityResponseExternal> input, String user,
                                                           boolean encrypt) {
        List<ActivityResponseExternal> result = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            ActivityResponseExternal item = input.get(i);
            if (item == null) {
                throw new IllegalArgumentException("Invalid external activity");
            }
            String title = item.getTitle();
            if (title != null) {
                String binding = "external:" + i;
                title = encrypt ? cipher.encrypt(title, binding, user) : cipher.decrypt(title, binding, user);
            }
            result.add(new ActivityResponseExternal(item.getId(), title, item.getDueDate(), item.isCompleted()));
        }
        return result;
    }

    private String revision(String user) {
        // Each Mongo write replaces its document's revision atomically. Old Redis keys
        // become unreachable without a Redis delete, including after process crashes.
        List<Activity> revisions = repository.findCacheRevisionsByUserId(user, Sort.by("_id"));
        List<String> parts = new ArrayList<>();
        for (Activity activity : revisions) {
            parts.add(activity.getId());
            parts.add(activity.getCacheRevision());
        }

        return hash(parts.toArray(new String[0]));
    }

    private void requireUser(String user) {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("userId is required for activity queries");
        }
    }

    private String key(String user, String kind, String id, String revision) {
        return "activities:v1:" + hash(user, kind, id, revision);
    }

    private String hash(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                if (value == null) {
                    digest.update((byte) 0);
                } else {
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    digest.update((byte) 1);
                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                    digest.update(bytes);
                }
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T read(String key, TypeReference<T> type) {
        try {
            String value = redis.opsForValue().get(key);
            return value == null ? null : json.readValue(value, type);
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Redis cache read failed; using primary source ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    private void write(String key, Object value) {
        try {
            redis.opsForValue().set(key, json.writeValueAsString(value), TTL);
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Redis cache write failed; using primary source ({})", e.getClass().getSimpleName());
        }
    }
}
