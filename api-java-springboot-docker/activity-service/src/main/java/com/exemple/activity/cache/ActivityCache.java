package com.exemple.activity.cache;

import com.exemple.activity.crypto.ActivityTitleCipher;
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

/**
 * Gerencia o cache Redis de atividades por usuário; revisões do MongoDB evitam
 * servir entradas internas desatualizadas e títulos são protegidos antes do armazenamento.
 */
@Component
public class ActivityCache {
    private static final Logger log = LoggerFactory.getLogger(ActivityCache.class);
    private static final Duration TTL = Duration.ofHours(24);
    private static final int MAX_REVISION_RETRIES = 5;
    private static final TypeReference<List<Activity>> INTERNAL = new TypeReference<>() {};
    private static final DefaultRedisScript<Long> WRITE_PAGE = new DefaultRedisScript<>(
            "redis.call('HSET', KEYS[1], ARGV[1], ARGV[2]); "
                    + "redis.call('EXPIRE', KEYS[1], ARGV[3]); return 1", Long.class);
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final ActivityRepository repository;
    private final ActivityTitleCipher cipher;

    /** Recebe as dependências de Redis, serialização, consulta de revisões e cifra. */
    public ActivityCache(StringRedisTemplate redis, ObjectMapper json, ActivityRepository repository,
                         ActivityTitleCipher cipher) {
        this.redis = redis;
        this.json = json;
        this.repository = repository;
        this.cipher = cipher;
    }

    /** Consulta uma atividade ou lista interna, repetindo a leitura se a revisão mudar durante a operação. */
    public List<Activity> internal(String user, String kind, String id, Supplier<List<Activity>> source) {
        requireUser(user);
        boolean itemQuery = "id".equals(kind);
        if (!itemQuery && !"all".equals(kind)) {
            throw new IllegalArgumentException("Unsupported internal activity query");
        }

        // A chave inclui a revisão atual do MongoDB, separando dados antigos dos atuais.
        for (int attempt = 0; attempt < MAX_REVISION_RETRIES; attempt++) {
            String revision = itemQuery ? itemRevision(user, id) : revision(user);
            String key = itemQuery ? itemKey(user, id, revision) : listKey(user, revision);
            List<Activity> cached = read(key, INTERNAL);
            if (isValidInternalCache(cached, user, itemQuery, id, revision)) {
                // Confirma novamente a revisão para não retornar uma entrada alterada durante a leitura.
                if (Objects.equals(revision, currentRevision(user, itemQuery, id))) {
                    return cached;
                }
                continue;
            }

            // Em caso de cache ausente ou inválido, consulta a fonte e verifica se a revisão mudou.
            List<Activity> result = source.get();
            if (!Objects.equals(revision, currentRevision(user, itemQuery, id))) {
                continue;
            }
            if (itemQuery && result.size() != 1) {
                throw new ResourceNotFoundException();
            }

            // Só armazena cópias protegidas; se a revisão mudar depois da gravação, descarta a chave.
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

    /** Reúne as atividades de uma página e o total correspondente à revisão consultada. */
    public record InternalPage(List<Activity> activities, long totalElements) {}

    /** Consulta uma página consistente com a revisão e a contagem atuais do usuário. */
    public InternalPage internalPage(String user, int page, int size, Supplier<List<Activity>> source) {
        requireUser(user);
        if (page < 0 || size <= 0) {
            throw new IllegalArgumentException("Invalid page or size");
        }
        // Token e contagem formam um retrato da lista, usado para validar página e total juntos.
        for (int attempt = 0; attempt < MAX_REVISION_RETRIES; attempt++) {
            ListRevision snapshot = listRevision(user);
            String key = pageListKey(user, snapshot.token());
            String field = page + ":" + size;
            long offset = (long) page * size;
            int expected = (int) Math.min(size, Math.max(0L, snapshot.count() - offset));
            if (expected == 0) {
                // Mesmo uma página vazia precisa corresponder à revisão ainda vigente.
                if (snapshot.equals(listRevision(user))) {
                    return new InternalPage(List.of(), snapshot.count());
                }
                continue;
            }
            // Rejeita páginas incompletas ou inválidas e confirma que o retrato não mudou.
            List<Activity> cached = readPage(key, field);
            if (cached != null && cached.size() == expected
                    && isValidInternalCache(cached, user, false, "", snapshot.token())) {
                if (snapshot.equals(listRevision(user))) {
                    return new InternalPage(cached, snapshot.count());
                }
                continue;
            }

            // A fonte deve devolver a quantidade esperada para o mesmo retrato antes de gravar no Redis.
            List<Activity> result = source.get();
            if (!snapshot.equals(listRevision(user))) {
                continue;
            }
            if (result.size() != expected) {
                continue;
            }
            // Se houver escrita concorrente após preencher o cache, remove a chave e tenta novamente.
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

    /** Tenta remover do Redis a entrada de uma revisão anterior da atividade. */
    public void invalidateActivity(String user, String id, String previousRevision) {
        requireUser(user);
        deleteCacheKey(itemKey(user, id, revisionToken(previousRevision)));
    }

    /** Captura a revisão da lista antes da escrita para permitir a limpeza posterior do cache. */
    public String listRevisionBeforeWrite(String user) {
        requireUser(user);
        try {
            return revision(user);
        } catch (DataAccessException e) {
            // A captura é oportunista: entradas antigas ainda expiram pelo TTL se não puderem ser removidas.
            log.warn("Could not capture list cache revision; old entries will expire ({})",
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** Tenta remover as entradas de lista e páginas associadas à revisão anterior. */
    public void invalidateList(String user, String previousRevision) {
        requireUser(user);
        if (previousRevision != null) {
            deleteCacheKey(listKey(user, previousRevision));
            deleteCacheKey(pageListKey(user, previousRevision));
        }
    }

    /** Seleciona a revisão atual do item ou da lista conforme a consulta. */
    private String currentRevision(String user, boolean itemQuery, String id) {
        return itemQuery ? itemRevision(user, id) : revision(user);
    }

    /** Busca no repositório a revisão da atividade pertencente ao usuário. */
    private String itemRevision(String user, String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Activity ID is required for item cache queries");
        }
        return repository.findCacheRevisionByIdAndUserId(id, user)
                .map(activity -> revisionToken(activity.getCacheRevision()))
                .orElseThrow(ResourceNotFoundException::new);
    }

    /** Representa uma revisão nula de registros legados com um token explícito. */
    private String revisionToken(String revision) {
        return revision == null ? "legacy:null" : revision;
    }

    /** Obtém o token da revisão atual da lista do usuário. */
    private String revision(String user) {
        return listRevision(user).token();
    }

    /** Associa o token da lista à quantidade de atividades que o originou. */
    private record ListRevision(String token, int count) {}

    /** Calcula a revisão da lista a partir dos IDs e revisões ordenados no repositório. */
    private ListRevision listRevision(String user) {
        // A ordenação estável faz o mesmo conjunto de IDs e revisões produzir o mesmo token.
        List<Activity> revisions = repository.findCacheRevisionsByUserId(user, Sort.by("_id"));
        List<String> parts = new ArrayList<>(revisions.size() * 2);
        for (Activity activity : revisions) {
            parts.add(activity.getId());
            parts.add(activity.getCacheRevision());
        }
        return new ListRevision(hash(parts.toArray(new String[0])), revisions.size());
    }

    /** Verifica proprietário, conteúdo protegido e, para item, ID e revisão da entrada em cache. */
    private boolean isValidInternalCache(List<Activity> cached, String user, boolean itemQuery, String id,
                                         String revision) {
        if (cached == null || (itemQuery && cached.size() != 1)) {
            return false;
        }
        try {
            // Além da propriedade e revisão, rejeita dados em texto claro ou com cifra não autenticável.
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

    /** Copia atividades sem título em texto claro, cifrando títulos legados quando necessário. */
    private List<Activity> protectInternal(List<Activity> activities, String user) {
        List<Activity> protectedActivities = new ArrayList<>();
        try {
            for (Activity activity : activities) {
                if (activity == null || !Objects.equals(user, activity.getUserId()) || activity.getId() == null) {
                    throw new IllegalArgumentException("Activity owner or ID mismatch");
                }
                // Copia os campos para não alterar os objetos devolvidos pela fonte.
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
                    // Títulos legados são cifrados antes de entrar no cache, sem alterar o documento original.
                    title = cipher.encrypt(activity.getTitle(), activity.getId(), user);
                }
                copy.setEncryptedTitle(title);
                protectedActivities.add(copy);
            }
            return protectedActivities;
        } catch (IllegalArgumentException | IllegalStateException e) {
            // Se não for possível proteger toda a lista, não armazena uma versão parcialmente segura.
            log.warn("Could not protect activities for caching ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Monta a chave Redis da lista interna para o usuário e a revisão. */
    private String listKey(String user, String revision) {
        return "activities:v3:{" + hash(user) + "}:list:" + hash(revision);
    }

    /** Monta a chave Redis que agrupa as páginas da revisão da lista. */
    private String pageListKey(String user, String revision) {
        return "activities:v4:{" + hash(user) + "}:list:" + hash(revision);
    }

    /** Monta a chave Redis de uma atividade e sua revisão, isolada por usuário. */
    private String itemKey(String user, String id, String revision) {
        return "activities:v3:{" + hash(user) + "}:item:" + hash(id, revision);
    }

    /** Calcula um hash SHA-256 de valores delimitados para compor chaves e revisões. */
    private String hash(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                // Marcadores de nulo e comprimentos evitam ambiguidades entre sequências de valores.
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

    /** Lê e desserializa uma entrada Redis; falhas são tratadas como ausência no cache. */
    private <T> T read(String key, TypeReference<T> type) {
        try {
            String value = redis.opsForValue().get(key);
            return value == null ? null : json.readValue(value, type);
        } catch (DataAccessException | JsonProcessingException e) {
            // Uma falha do Redis ou JSON inválido funciona como cache miss, não como falha da consulta.
            log.warn("Redis cache read failed; using primary source ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Lê uma página do hash Redis, tratando entradas inválidas ou falhas como ausência. */
    private List<Activity> readPage(String key, String field) {
        try {
            Object value = redis.opsForHash().get(key, field);
            return value == null ? null : json.readValue((String) value, INTERNAL);
        } catch (DataAccessException | JsonProcessingException | ClassCastException e) {
            // O chamador pode refazer a consulta na fonte se a página não puder ser lida.
            log.warn("Redis page read failed; using primary source ({})", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Grava uma página e define o prazo de expiração atomicamente por script Redis. */
    private void writePage(String key, String field, List<Activity> activities) {
        try {
            // O script grava o campo e renova o TTL numa única operação atômica no Redis.
            redis.execute(WRITE_PAGE, List.of(key), field, json.writeValueAsString(activities),
                    Long.toString(TTL.toSeconds()));
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Redis page write failed; using primary source ({})", e.getClass().getSimpleName());
        }
    }

    /** Serializa e grava uma entrada Redis com prazo de expiração. */
    private void write(String key, Object value) {
        try {
            // Define o TTL junto com o valor para limitar a permanência das revisões antigas.
            redis.opsForValue().set(key, json.writeValueAsString(value), TTL);
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Redis cache write failed; using primary source ({})", e.getClass().getSimpleName());
        }
    }

    /** Tenta remover uma chave; em caso de falha, ela permanece até expirar. */
    private void deleteCacheKey(String key) {
        try {
            redis.delete(key);
        } catch (DataAccessException e) {
            // A revisão nova deixa a chave antiga fora das próximas consultas, mesmo se a remoção falhar.
            log.warn("Redis cache cleanup failed; the new Mongo revision makes the old key unreachable ({})",
                    e.getClass().getSimpleName());
        }
    }

    /** Exige um usuário não vazio para isolar as consultas em cache. */
    private void requireUser(String user) {
        if (user == null || user.isBlank()) {
            throw new IllegalArgumentException("userId is required for activity queries");
        }
    }
}
