package com.exemple.activity.service;

import com.exemple.activity.audit.AuditLogPublisher;
import com.exemple.activity.cache.ActivityCache;
import com.exemple.activity.crypto.ActivityTitleCipher;
import com.exemple.activity.dto.ActivityCreateRequest;
import com.exemple.activity.dto.ActivityUpdateRequest;
import com.exemple.activity.exception.DuplicateActivityTitleException;
import com.exemple.activity.exception.ResourceNotFoundException;
import com.exemple.activity.mapper.ActivityMapper;
import com.exemple.activity.model.Activity;
import com.exemple.activity.producer.ActivityEventPublisher;
import com.exemple.activity.repository.ActivityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Pageable;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Verifica conflitos de títulos persistidos, incluindo registros cifrados e legados. */
class ActivityTitleUniquenessTest {
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final ActivityEventPublisher publisher = mock(ActivityEventPublisher.class);
    private final ActivityTitleCipher cipher = new ActivityTitleCipher(Base64.getEncoder().encodeToString(new byte[32]));
    private final ActivityService service = new ActivityService(mock(ActivityMapper.class), cipher,
            mock(AuditLogPublisher.class), publisher, repository, mock(ActivityCache.class),
            mock(ExternalActivityClient.class), mock(com.exemple.activity.service.OperationTrackingService.class));

    /** Um título criptografado de outro usuário impede o cadastro mesmo com outra capitalização. */
    @Test
    void createRejectsEncryptedDuplicateFromAnotherUser() {
        Activity existing = encrypted("old", "other", "Título 123");
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(List.of(existing));

        assertThrows(DuplicateActivityTitleException.class, () -> service.createActivity(
                new ActivityCreateRequest(null, "TÍTULO 123", false), "user", "POST /activities/create"));
        verifyNoInteractions(publisher);
    }

    /** Um título legado também é comparado após normalização Unicode. */
    @Test
    void createRejectsNormalizedLegacyTitle() {
        Activity existing = new Activity();
        existing.setId("old");
        existing.setTitle("Ac\u0327a\u0303o 1");
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(List.of(existing));
        assertThrows(DuplicateActivityTitleException.class, () -> service.createActivity(
                new ActivityCreateRequest(null, "AÇÃO 1", false), "user", "POST"));
        verifyNoInteractions(publisher);
    }

    /** A busca continua após o primeiro lote, sem materializar todos os títulos de uma vez. */
    @Test
    void scansSubsequentBatches() {
        List<Activity> first = IntStream.range(0, 100).mapToObj(index -> {
            Activity activity = new Activity();
            activity.setId(String.format("%03d", index));
            activity.setTitle("Outro " + index);
            return activity;
        }).toList();
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(first);
        when(repository.findTitleCandidatesAfter(eq("099"), any(Pageable.class)))
                .thenReturn(List.of(encrypted("100", "another-user", "Exemplo")));

        assertThrows(DuplicateActivityTitleException.class, () -> service.createActivity(
                new ActivityCreateRequest(null, "exemplo", false), "user", "POST"));
        verify(repository).findTitleCandidatesAfter(eq("099"), any(Pageable.class));
        verifyNoInteractions(publisher);
    }

    /** Atualizações podem manter o próprio título, mas não adotar o de outra atividade. */
    @Test
    void updateIgnoresOwnTitleButRejectsAnotherActivity() {
        Activity own = encrypted("own", "user", "Exemplo");
        when(repository.findByIdAndUserId("own", "user")).thenReturn(Optional.of(own));
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(List.of(own));
        ActivityUpdateRequest request = new ActivityUpdateRequest("EXEMPLO", true);
        service.updateActivity("own", request, "user", "PUT");
        verify(publisher).publishUpdate(eq("user"), eq("own"), eq(request), isNull());

        reset(publisher);
        when(repository.findTitleCandidates(any(Pageable.class)))
                .thenReturn(List.of(own, encrypted("other", "another-user", "exemplo")));
        assertThrows(DuplicateActivityTitleException.class,
                () -> service.updateActivity("own", request, "user", "PUT"));
        verifyNoInteractions(publisher);
    }

    /** Falha do MongoDB não deve ser interpretada como título disponível. */
    @Test
    void databaseFailurePreventsPublication() {
        when(repository.findTitleCandidates(any(Pageable.class)))
                .thenThrow(new DataAccessResourceFailureException("MongoDB indisponível"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.createActivity(
                new ActivityCreateRequest(null, "Exemplo", false), "user", "POST"));
        verifyNoInteractions(publisher);
    }

    /** Falha na descriptografia não libera o cadastro sem verificar o título. */
    @Test
    void unreadableTitlePreventsPublication() {
        Activity damaged = encrypted("old", "other", "Exemplo");
        damaged.setEncryptedTitle("formato inválido");
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(List.of(damaged));
        assertThrows(IllegalArgumentException.class, () -> service.createActivity(
                new ActivityCreateRequest(null, "Exemplo", false), "user", "POST"));
        verifyNoInteractions(publisher);
    }

    /** Quando não existe conflito, o evento segue para publicação. */
    @Test
    void uniqueTitleIsPublished() {
        Activity existing = encrypted("old", "other", "Diferente");
        when(repository.findTitleCandidates(any(Pageable.class))).thenReturn(List.of(existing));
        com.exemple.activity.dto.ActivityOperationResponse created = service.createActivity(
                new ActivityCreateRequest(null, "Exemplo", false), "user", "POST");
        verify(publisher).publishCreate(eq("user"), argThat(value -> value.id().equals(created.id())), isNull());
    }
    /** A checagem de proprietário ocorre antes da pesquisa global de títulos. */
    @Test
    void updateRequiresOwnedActivity() {
        assertThrows(ResourceNotFoundException.class, () -> service.updateActivity("missing",
                new ActivityUpdateRequest("Exemplo", false), "user", "PUT"));
        verify(repository, never()).findTitleCandidates(any(Pageable.class));
        verifyNoInteractions(publisher);
    }

    private Activity encrypted(String id, String user, String title) {
        Activity activity = new Activity();
        activity.setId(id);
        activity.setUserId(user);
        activity.setEncryptedTitle(cipher.encrypt(title, id, user));
        return activity;
    }
}
