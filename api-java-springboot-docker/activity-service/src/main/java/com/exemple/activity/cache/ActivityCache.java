package com.exemple.activity.cache;

import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityResponseExternal;
import com.exemple.activity.exception.DependencyUnavailableException;
import com.exemple.activity.exception.ResourceNotFoundException;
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
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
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
    private static final int MAX_REVISION_RETRIES = 5;
    private static final TypeReference<List<Activity>> INTERNAL = new TypeReference<>() {};
    private static final TypeReference<List<ActivityResponseExternal>> EXTERNAL = new TypeReference<>() {};
    private static final DefaultRedisScript<Long> WRITE_PAGE = new DefaultRedisScript<>(
            "redis.call('HSET', KEYS[1], ARGV[1], ARGV[2]); "
                    + "redis.call('EXPIRE', KEYS[1], ARGV[3]); return 1", Long.class);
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
        boolean itemQuery = "id".equals(kind);
        if (!itemQuery && !"all".equals(kind)) {
            throw new IllegalArgumentException("Unsupported internal activity query");
        }

        for (int attempt = 0; attempt < MAX_REVISION_RETRIES; attempt++) {
            String revision = itemQuery ? itemRevision(user, id) : revision(user);
            String key = itemQuery ? itemKey(user, id, revision) : listKey(user, revision);
            List<Activity> cached = read(key, INTERNAL);
            if (isValidInternalCache(cached, user, itemQuery, id, revision)) {
                if (Objects.equals(revision, currentRevision(user, itemQuery, id))) {
                    return cached;
                }
                continue;
            }

            List<Activity> result = source.get();
            if (!Objects.equals(revision, currentRevision(user, itemQuery, id))) {
                continue;
            }
            if (itemQuery && result.size() != 1) {
                throw new ResourceNotFoundException();
            }

            List<Activity> protectedActivities = protectInternal(result, user);
            if (protectedActivities != null) {
                write(key, protectedActivities);
            }
            if (Objects.equals(revision, currentRevision(user, itemQuery, id))) {
                return result;
            }
            deleteCacheKey(key);
        }
        throw new DependencyUnavailableException(
                "A atividade foi alterada durante a consulta; tente novamente",
                new IllegalStateException("Activity cache revision changed repeatedly"));
    }

    public record InternalPage(List<Activity> activities, long totalElements) {}

    public InternalPage internalPage(String user, int page, int size, Supplier<List<Activity>> source) {
        requireUser(user);
        if (page < 0 || size <= 0) {
            throw new IllegalArgumentException("Invalid page or size");
        }
        for (int attempt = 0; attempt < MAX_REVISION_RETRIES; attempt++) {
            ListRevision snapshot = listRevision(user);
            String key = pageListKey(user, snapshot.token());
            String field = page + ":" + size;
            long offset = (long) page * size;
            int expected = (int) Math.min(size, Math.max(0L, snapshot.count() - offset));
            if (expected == 0) {
                if (snapshot.equals(listRevision(user))) {
                    return new InternalPage(List.of(), snapshot.count());
                }
                continue;
            }
            List<Activity> cached = readPage(key, field);
            if (cached != null && cached.size() == expected
                    && isValidInternalCache(cached, user, false, "", snapshot.token())) {
                if (snapshot.equals(listRevision(user))) {
                    return new InternalPage(cached, snapshot.count());
                }
                continue;
            }

            List<Activity> result = source.get();
            if (!snapshot.equals(listRevision(user))) {
                continue;
            }
            if (result.size() != expected) {
                continue;
            }
            List<Activity> protectedActivities = protectInternal(result, user);
            if (protectedActivities != null) {
                writePage(key, field, protectedActivities);
            }
            if (snapshot.equals(listRevision(user))) {
                return new InternalPage(result, snapshot.count());
            }
            deleteCacheKey(key);
        }
        throw new DependencyUnavailableException(
                "A atividade foi alterada durante a consulta; tente novamente",
                new IllegalStateException("Activity cache revision changed repeatedly"));
    }

    public List<ActivityResponseExternal> external(String user, Supplier<List<ActivityResponseExternal>> source) {
        requireUser(user);
        String key = externalKey(user);
        List<ActivityResponseExternal> cached = read(key, EXTERNAL);
        if (cached != null) {
            try {
                return externalTitles(cached, user, false);
            } catch (IllegalArgumentException | IllegalStateException e) {
                log.warn("Invalid external cache entry; consulting API ({})", e.getClass().getSimpleName());
            }
        }

        List<ActivityResponseExternal> result = source.get();
        try {
            write(key, externalTitles(result, user, true));
        } catch (IllegalArgumentException | IllegalStateException e) {
            log.warn("Could not protect external activities for caching ({})", e.getClass().getSimpleName());
        }
        return result;
    }

    public void invalidateActivity(String user, String id, String previousRevision) {
        requireUser(user);
        deleteCacheKey(itemKey(user, id, revisionToken(previousRevision)));
    }

    public String listRevisionBeforeWrite(String user) {
        requireUser(user);
        try {
            return revision(user);
        } catch (DataAccessException e) {
            log.warn("Could not capture list cache revision; old entries will expire ({})",
                    e.getClass().getSimpleName());
            return null;
        }
    }

    public void invalidateList(String user, String previousRevision) {
        requireUser(user);
        if (previousRevision != null) {
            deleteCacheKey(listKey(user, previousRevision));
            deleteCacheKey(pageListKey(user, previousRevision));
        }
    }

    private String currentRevision(String user, boolean itemQuery, String id) {
        return itemQuery ? itemRevision(user, id) : revision(user);
    }

    private String itemRevision(String user, String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Activity ID is required for item cache queries");
        }
        return repository.findCacheRevisionByIdAndUserId(id, user)
                .map(activity -> revisionToken(activity.getCacheRevision()))
                .orElseThrow(ResourceNotFoundException::new);
    }

    private String revisionToken(String revision) {
        return revision == null ? "legacy:null" : revision;
    }

    private String revision(String user) {
        return listRevision(user).token();
    }

    private record ListRevision(String token, int count) {}

    private ListRevision listRevision(String user) {
        List<Activity> revisions = repository.findCacheRevisionsByUserId(user, Sort.by("_id"));
        List<String> parts = new ArrayList<>(revisions.size() * 2);
        for (Activity activity : revisions) {
            parts.add(activity.getId());
            parts.add(activity.getCacheRevision());
        }
        return new ListRevision(hash(parts.toArray(new String[0])), revisions.size());
    }

    private boolean isValidInternalCache(List<Activity> cached, String user, boolean itemQuery, String id,
                                         String revision) {
        if (cached == null || (itemQuery && cached.size() != 1)) {
            return false;
        }
        try {
            for (Activity activity : cached) {
                if (activity == null || activity.getId() == null
                        || !Objects.equals(user, activity.getUserId()) || activity.getTitle() != null
                        || (itemQuery && (!Objects.equals(id, activity.getId())
                        || !Objects.equals(revision, revisionToken(activity.getCacheRevision()))))) {
                    return false;
                }
                if (activity.getEncryptedTitle() != null) {
                    cipher.decrypt(activity.getEncryptedTitle(), activity.getId(), user);
                }
            }
            return true;
        } catch (IllegalArgumentException | IllegalStateException e) {
            log.warn("Invalid internal cache entry; consulting MongoDB ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    private List<Activity> protectInternal(List<Activity> activities, String user) {
        List<Activity> protectedActivities = new ArrayList<>();
        try {
            for (Activity activity : activities) {
                if (activity == null || !Objects.equals(user, activity.getUserId()) || activity.getId() == null) {
                    throw new IllegalArgumentException("Activity owner or ID mismatch");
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
            return protectedActivities;
        } catch (IllegalArgumentException | IllegalStateException e) {
            log.warn("Could not protect activities for caching ({})", e.getClass().getSimpleName());
            return null;
        }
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

    private String listKey(String user, String revision) {
        return "activities:v3:{" + hash(user) + "}:list:" + hash(revision);
    }

    private String pageListKey(String user, String revision) {
        return "activities:v4:{" + hash(user) + "}:list:" + hash(revision);
    }

    private String itemKey(String user, String id, String revision) {
        return "activities:v3:{" + hash(user) + "}:item:" + hash(id, revision);
    }

    private String externalKey(String user) {
        return "activities:v3:{" + hash(user) + "}:external";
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
                    digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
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

    private List<Activity> readPage(String key, String field) {
        try {
            Object value = redis.opsForHash().get(key, field);
            return value == null ? null : json.readValue((String) value, INTERNAL);
        } catch (DataAccessException | JsonProcessingException | ClassCastException e) {
            log.warn("Redis page read failed; using primary source ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    private void writePage(String key, String field, List<Activity> activities) {
        try {
            redis.execute(WRITE_PAGE, List.of(key), field, json.writeValueAsString(activities),
                    Long.toString(TTL.toSeconds()));
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Redis page write failed; using primary source ({})", e.getClass().getSimpleName());
        }
    }

    private void write(String key, Object value) {
        try {
            redis.opsForValue().set(key, json.writeValueAsString(value), TTL);
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Redis cache write failed; using primary source ({})", e.getClass().getSimpleName());
        }
    }

    private void deleteCacheKey(String key) {
        try {
            redis.delete(key);
        } catch (DataAccessException e) {
            log.warn("Redis cache cleanup failed; the new Mongo revision makes the old key unreachable ({})",
                    e.getClass().getSimpleName());
        }
    }

    private void requireUser(String user) {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("userId is required for activity queries");
        }
    }
}
