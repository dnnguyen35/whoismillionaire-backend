package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.support.AudioUploadTicketFixtures;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.AudioUploadTicketFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioUploadTicketFixtures.ENDPOINT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** SQL/ORM boundaries and meaningful completion invariants, not actual R2 finalization. */
class AudioUploadTicketPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private AudioUploadTicketRepository tickets;
    @Autowired private AudioAssetLocationRepository locations;
    @Autowired private AudioAssetRepository assets;
    @Autowired private EntityManagerFactory entityManagers;
    private AudioUploadTicketFixtures fixture;

    @BeforeEach void ownedCatalog() {
        fixture = new AudioUploadTicketFixtures(jdbc, NOW);
        fixture.seedV20();
    }

    @AfterEach void cleanup() { if (fixture != null) fixture.removeOwned(); }

    @Test
    void committedTicketAndCompletionReloadKeepExactLazyBindingsAndIdempotentReceipt() {
        UUID request = UUID.randomUUID();
        UUID id = tx().execute(status -> ticket(request).getId());
        tx().executeWithoutResult(status -> {
            var ticket = tickets.findByUploaderAndRequestId(fixture.owner, request).orElseThrow();
            assertThat(ticket.getId()).isEqualTo(id);
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
            assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
            assertThat(ticket.getCompletedAsset()).isNull();
            assertThat(ticket.getCompletedAt()).isNull();
            assertThat(ticket.getRevision()).isZero();
            assertThat(ticket.getStagingKey()).isEqualTo("staging/" + id + ".mp3");
            assertThat(ticket.getEndpoint()).isEqualTo(ENDPOINT);
            assertThat(ticket.getBucket()).isEqualTo(BUCKET);
            assertThat(ticket.getCreatedAt()).isEqualTo(NOW);
            assertThat(ticket.getExpiresAt()).isEqualTo(NOW.plusSeconds(60));
            assertThat(Hibernate.isInitialized(ticket.getAdvisorResponse())).isFalse();
            assertThat(Hibernate.isInitialized(ticket.getAuthSession())).isFalse();
            assertThat(Hibernate.isInitialized(ticket.getUploadedByAccount())).isFalse();
            assertThat(ticket.getAdvisorResponse().getId()).isEqualTo(fixture.response);
            assertThat(ticket.getAuthSession().getId()).isEqualTo(fixture.family);
            assertThat(ticket.getUploadedByAccount().getId()).isEqualTo(fixture.owner);
            assertThat(ticket.getAdvisorResponse().getQuestionVersion().getVersion()).isEqualTo(1);
            assertThat(ticket.getAdvisorResponse().getQuestionVersion().getQuestion().getCurrentVersion()).isEqualTo(2);
            assertThat(tickets.findByUploaderAndRequestId(fixture.otherOwner, request)).isEmpty();
            assertThat(locations.findById(fixture.legacyAsset)).isEmpty();
        });
        UUID assetId = tx().execute(status -> {
            var location = location();
            tickets.lockCurrent(id).orElseThrow().complete(location, NOW.plusSeconds(1));
            return location.getId();
        });
        var before = snapshot(); var history = fixture.history();
        tx().executeWithoutResult(status -> {
            var ticket = tickets.lockCurrent(id).orElseThrow();
            assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
            assertThat(ticket.getCompletedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(ticket.getRevision()).isEqualTo(1);
            assertThat(Hibernate.isInitialized(ticket.getCompletedAsset())).isFalse();
            assertThat(ticket.getCompletedAsset().getId()).isEqualTo(assetId);
            var location = locations.findById(assetId).orElseThrow();
            assertThat(location.getId()).isEqualTo(location.getAsset().getId());
            assertThat(location.getProvider()).isEqualTo("R2");
            assertThat(location.getCreatedAt()).isEqualTo(NOW);
            assertThat(location.getAsset().getStorageKey()).isEqualTo(assetId + ".mp3");
            // Same-result replay keeps the original receipt even after the upload window closes.
            ticket.complete(location, NOW.plusSeconds(61));
        });
        assertThat(snapshot()).isEqualTo(before);
        assertThat(fixture.history()).isEqualTo(history);
    }

    @Test
    void ticketInputsAndFinalLocationCannotBeOverwrittenDuringCompletion() {
        UUID request = UUID.randomUUID();
        UUID id = tx().execute(status -> ticket(request).getId());
        UUID assetId = tx().execute(status -> {
            var location = location();
            var ticket = tickets.findById(id).orElseThrow();
            ReflectionTestUtils.setField(ticket, "uploadedByAccount", entities.getReference(Account.class, fixture.otherOwner));
            ReflectionTestUtils.setField(ticket, "authSession", entities.getReference(AuthSession.class, fixture.otherFamily));
            ReflectionTestUtils.setField(ticket, "advisorResponse", entities.getReference(AdvisorResponse.class, fixture.otherResponse));
            ReflectionTestUtils.setField(ticket, "requestId", UUID.randomUUID());
            ReflectionTestUtils.setField(ticket, "endpoint", "https://changed.example.test");
            ReflectionTestUtils.setField(ticket, "bucket", "changed");
            ReflectionTestUtils.setField(ticket, "stagingKey", "changed");
            ReflectionTestUtils.setField(ticket, "createdAt", NOW.minusSeconds(1));
            ReflectionTestUtils.setField(ticket, "expiresAt", NOW.plusSeconds(120));
            ReflectionTestUtils.setField(ticket, "status", AudioUploadTicketStatus.COMPLETED);
            ReflectionTestUtils.setField(ticket, "completedAsset", location.getAsset());
            ReflectionTestUtils.setField(ticket, "completedAt", NOW.plusSeconds(1));
            ReflectionTestUtils.setField(location, "endpoint", "https://changed.example.test");
            ReflectionTestUtils.setField(location, "bucket", "changed");
            return location.getId();
        });
        tx().executeWithoutResult(status -> {
            var stored = tickets.findByUploaderAndRequestId(fixture.owner, request).orElseThrow();
            assertThat(stored.getUploadedByAccount().getId()).isEqualTo(fixture.owner);
            assertThat(stored.getAdvisorResponse().getId()).isEqualTo(fixture.response);
            assertThat(stored.getAuthSession().getId()).isEqualTo(fixture.family);
            assertThat(stored.getStagingKey()).isEqualTo("staging/" + id + ".mp3");
            assertThat(stored.getEndpoint()).isEqualTo(ENDPOINT);
            assertThat(stored.getBucket()).isEqualTo(BUCKET);
            assertThat(stored.getCreatedAt()).isEqualTo(NOW);
            assertThat(stored.getExpiresAt()).isEqualTo(NOW.plusSeconds(60));
            assertThat(stored.getCompletedAsset().getId()).isEqualTo(assetId);
            assertThat(stored.getRevision()).isEqualTo(1);
            var location = locations.findById(assetId).orElseThrow();
            assertThat(location.getEndpoint()).isEqualTo(ENDPOINT);
            assertThat(location.getBucket()).isEqualTo(BUCKET);
        });
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 60})
    void pendingCompletionRejectsBeforeCreationAndExactlyAtExpiryWithoutWrites(long seconds) {
        UUID id = tx().execute(status -> ticket(UUID.randomUUID()).getId());
        UUID assetId = tx().execute(status -> location().getId());
        var before = snapshot();
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> tickets.lockCurrent(id).orElseThrow()
                .complete(locations.findById(assetId).orElseThrow(), NOW.plusSeconds(seconds))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void wrongOwnerOrDifferentCompletedResultCannotReplaceReceipt() {
        UUID id = tx().execute(status -> ticket(UUID.randomUUID()).getId());
        UUID wrong = tx().execute(status -> {
            var asset = new AudioAsset(entities.getReference(AdvisorResponse.class, fixture.response),
                    entities.getReference(AudioUploadPolicy.class, fixture.policy), 1024, 20971520, 12345, "c".repeat(64),
                    entities.getReference(Account.class, fixture.otherOwner), NOW);
            assets.saveAndFlush(asset);
            return locations.saveAndFlush(new AudioAssetLocation(asset, ENDPOINT, BUCKET)).getId();
        });
        var before = snapshot();
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> tickets.lockCurrent(id).orElseThrow()
                .complete(locations.findById(wrong).orElseThrow(), NOW.plusSeconds(1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
        tx().executeWithoutResult(status -> tickets.lockCurrent(id).orElseThrow().complete(location(), NOW.plusSeconds(1)));
        before = snapshot();
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> tickets.lockCurrent(id).orElseThrow()
                .complete(location(), NOW.plusSeconds(2)))).isInstanceOf(IllegalStateException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void expiryCandidatesAreBoundedStableAndExcludeCompletedReceipts() {
        var ids = tx().execute(status -> {
            UUID first = ticket(UUID.randomUUID()).getId();
            UUID second = ticket(UUID.randomUUID()).getId();
            var completed = ticket(UUID.randomUUID());
            completed.complete(location(), NOW.plusSeconds(1));
            return List.of(first, second).stream().sorted(Comparator.naturalOrder()).toList();
        });
        var before = snapshot();
        tx().executeWithoutResult(status -> {
            assertThat(tickets.findExpiredPending(NOW.plusSeconds(59), 10)).isEmpty();
            assertThat(tickets.findExpiredPending(NOW.plusSeconds(60), 1)).extracting(AudioUploadTicket::getId).containsExactly(ids.getFirst());
            assertThat(tickets.findExpiredPending(NOW.plusSeconds(60), 10)).extracting(AudioUploadTicket::getId).containsExactlyElementsOf(ids);
            assertThat(tickets.lockCurrent(UUID.randomUUID())).isEmpty();
            assertThatThrownBy(() -> tickets.findExpiredPending(NOW, 0))
                    .isInstanceOf(InvalidDataAccessApiUsageException.class).hasRootCauseInstanceOf(IllegalArgumentException.class);
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void flushedCompletionRollsBackAssetLocationAndTicketTogether() {
        UUID id = tx().execute(status -> ticket(UUID.randomUUID()).getId());
        var before = snapshot(); var history = fixture.history();
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            tickets.lockCurrent(id).orElseThrow().complete(location(), NOW.plusSeconds(1));
            entities.flush();
            throw new IllegalStateException("deliberate finalization rollback");
        })).isInstanceOf(IllegalStateException.class).hasMessage("deliberate finalization rollback");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(fixture.history()).isEqualTo(history);
    }

    @Test
    void staleCompletionCannotReplaceCommittedWinnerAndLockRefreshesManagedState() {
        UUID id = tx().execute(status -> ticket(UUID.randomUUID()).getId());
        UUID firstId = tx().execute(status -> location().getId());
        UUID secondId = tx().execute(status -> location().getId());
        try (var first = entityManagers.createEntityManager(); var second = entityManagers.createEntityManager()) {
            first.getTransaction().begin(); second.getTransaction().begin();
            try {
                var winner = first.find(AudioUploadTicket.class, id);
                var stale = second.find(AudioUploadTicket.class, id);
                winner.complete(first.find(AudioAssetLocation.class, firstId), NOW.plusSeconds(1));
                first.getTransaction().commit();
                var committed = snapshot();
                stale.complete(second.find(AudioAssetLocation.class, secondId), NOW.plusSeconds(2));
                assertThatThrownBy(second::flush).isInstanceOf(OptimisticLockException.class);
                second.getTransaction().rollback();
                assertThat(snapshot()).isEqualTo(committed);
            } finally {
                if (first.getTransaction().isActive()) first.getTransaction().rollback();
                if (second.getTransaction().isActive()) second.getTransaction().rollback();
            }
        }
        // A separate pending ticket demonstrates refresh of an already-managed stale instance.
        UUID pendingId = tx().execute(status -> ticket(UUID.randomUUID()).getId());
        UUID resultId = tx().execute(status -> location().getId());
        tx().executeWithoutResult(status -> {
            var stale = tickets.findById(pendingId).orElseThrow();
            try (var writer = entityManagers.createEntityManager()) {
                writer.getTransaction().begin();
                try {
                    writer.find(AudioUploadTicket.class, pendingId).complete(writer.find(AudioAssetLocation.class, resultId), NOW.plusSeconds(1));
                    writer.getTransaction().commit();
                } finally { if (writer.getTransaction().isActive()) writer.getTransaction().rollback(); }
            }
            assertThat(stale.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
            var refreshed = tickets.lockCurrent(pendingId).orElseThrow();
            assertThat(refreshed).isSameAs(stale);
            assertThat(refreshed.getStatus()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
            assertThat(refreshed.getCompletedAsset().getId()).isEqualTo(resultId);
            assertThat(refreshed.getCompletedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(refreshed.getRevision()).isEqualTo(1);
            assertThat(entities.getLockMode(refreshed)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
        });
    }

    private AudioUploadTicket ticket(UUID request) {
        return tickets.saveAndFlush(new AudioUploadTicket(entities.getReference(Account.class, fixture.owner),
                entities.getReference(AuthSession.class, fixture.family), entities.getReference(AdvisorResponse.class, fixture.response),
                request, ENDPOINT, BUCKET, NOW, NOW.plusSeconds(60)));
    }

    private AudioAssetLocation location() {
        var asset = new AudioAsset(entities.getReference(AdvisorResponse.class, fixture.response),
                entities.getReference(AudioUploadPolicy.class, fixture.policy), 1024, 20971520, 12345, "c".repeat(64),
                entities.getReference(Account.class, fixture.owner), NOW);
        assets.saveAndFlush(asset);
        return locations.saveAndFlush(new AudioAssetLocation(asset, ENDPOINT, BUCKET));
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }
}
