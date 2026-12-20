package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.AudioUploadTicketStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage.PromotedAudio;
import com.whoisthegambleking.backend.mapper.AudioUploadAcceptanceMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioUploadPolicyRepository;
import com.whoisthegambleking.backend.repository.AudioUploadTicketRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.AudioPromotionFixtures.promote;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioUploadAcceptanceServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AudioUploadPolicyRepository policies;
    @Mock private AudioUploadTicketRepository tickets;
    @Mock private AudioAssetRepository assets;
    @Mock private AudioAssetLocationRepository locations;
    @Mock private AdminAuditLogRepository audits;
    @Mock private Clock clock;
    private Instant currentTime = NOW;
    private final Account actor = new Account("admin@example.test", "fixture-hash", AccountRole.ADMIN, NOW.minusSeconds(60));
    private final Player player = new Player("Administrator", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(600));
    private final AdvisorResponse response = mock(AdvisorResponse.class);
    private AudioUploadTicket ticket;
    private PromotedAudio promotion;

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, actor.getId(), family.getId(), AccountRole.ADMIN);
    }
    private AudioUploadAcceptanceService service() {
        return new AudioUploadAcceptanceService(identities, sessions, policies, tickets, assets, locations, audits,
                properties(), Mappers.getMapper(AudioUploadAcceptanceMapper.class), clock);
    }
    @BeforeEach void fixture() {
        player.linkAccount(actor, NOW.minusSeconds(60));
        lenient().when(clock.instant()).thenAnswer(call -> currentTime);
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(response.getId()).thenReturn(UUID.randomUUID());
        ticket = new AudioUploadTicket(actor, family, response, UUID.randomUUID(), ENDPOINT, BUCKET, NOW.minusSeconds(10), NOW.plusSeconds(300));
        promotion = promote(ticket, AudioAsset.newIdentity(NOW.minusSeconds(1)));
        lenient().when(tickets.lockCurrent(ticket.getId())).thenReturn(Optional.of(ticket));
        lenient().when(policies.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(assets.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        lenient().when(locations.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test void acceptsMeasuredReceiptWithReservedIdentityAndDefaultPolicy() {
        var result = service().accept(principal(), ticket.getId(), promotion);
        assertThat(result.assetId()).isEqualTo(promotion.identity().id());
        assertThat(result.assetId().version()).isEqualTo(7);
        assertThat(result.createdAt()).isEqualTo(promotion.identity().createdAt());
        assertThat(result.acceptedAt()).isEqualTo(NOW);
        assertThat(result.status()).isEqualTo(AudioAssetStatus.DRAFT);
        assertThat(result.byteSize()).isEqualTo(promotion.byteSize());
        assertThat(result.durationMillis()).isEqualTo(promotion.durationMillis());
        assertThat(result.contentSha256()).isEqualTo(promotion.sha256());
        assertThat(result.acceptedMaxBytes()).isEqualTo(20971520);
        assertThat(result.replayed()).isFalse();
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.COMPLETED);
        var policy = ArgumentCaptor.forClass(AudioUploadPolicy.class); verify(policies).saveAndFlush(policy.capture());
        assertThat(policy.getValue().getRevision()).isZero();
        assertThat(policy.getValue().getCreatedByAccount()).isSameAs(actor);
        var asset = ArgumentCaptor.forClass(AudioAsset.class); verify(assets).saveAndFlush(asset.capture());
        assertThat(asset.getValue().getStorageKey()).isEqualTo(promotion.key());
        assertThat(asset.getValue().getUploadedByAccount()).isSameAs(actor);
        assertThat(asset.getValue().getApprovedAt()).isNull();
        verify(audits).save(any());
    }

    @ParameterizedTest @ValueSource(longs={1251,41943040})
    void snapshotsCurrentPolicyCappedByServer(long limit) {
        when(policies.lockCurrent()).thenReturn(Optional.of(new AudioUploadPolicy(limit, actor, NOW.minusSeconds(5))));
        var result = service().accept(principal(), ticket.getId(), promotion);
        assertThat(result.acceptedMaxBytes()).isEqualTo(Math.min(limit, properties().serverMaxBytes()));
        verify(policies, never()).saveAndFlush(any());
    }

    private void completed() {
        var asset = new AudioAsset(promotion.identity(), response, new AudioUploadPolicy(20971520, actor, NOW.minusSeconds(5)),
                promotion.byteSize(), 20971520, promotion.durationMillis(), promotion.sha256(), actor);
        ticket.complete(new AudioAssetLocation(asset, ENDPOINT, BUCKET), NOW.minusMillis(500));
        ReflectionTestUtils.setField(asset, "status", AudioAssetStatus.DISABLED);
        currentTime = ticket.getExpiresAt();
        lenient().when(policies.lockCurrent()).thenReturn(Optional.of(new AudioUploadPolicy(1, actor, NOW)));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void completedReplayKeepsOriginalReceiptEvenAfterReviewExpiryAndCapChange(boolean competingPromotion) {
        completed();
        var proof = competingPromotion ? promote(ticket, AudioAsset.newIdentity(NOW)) : null;
        var result = service().accept(principal(), ticket.getId(), proof);
        assertThat(result.replayed()).isTrue();
        assertThat(result.assetId()).isEqualTo(promotion.identity().id());
        assertThat(result.status()).isEqualTo(AudioAssetStatus.DRAFT);
        assertThat(result.acceptedMaxBytes()).isEqualTo(20971520);
        assertThat(result.acceptedAt()).isEqualTo(NOW.minusMillis(500));
        verifyNoInteractions(assets, locations, audits); verify(policies, never()).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(strings={"owner","family","ticket","receipt-owner","receipt-family","receipt-response","receipt-location","config-location"})
    void rejectsForeignBindingBeforeAcceptingOrReplaying(String scenario) {
        var expected = ErrorCode.AUDIO_UPLOAD_CONFLICT;
        if (scenario.equals("owner")) {
            ReflectionTestUtils.setField(ticket, "uploadedByAccount", new Account("other@example.test","hash",AccountRole.ADMIN,NOW));
            expected = ErrorCode.FORBIDDEN;
        } else if (scenario.equals("family")) {
            ReflectionTestUtils.setField(ticket, "authSession", new AuthSession(player,PrincipalType.ACCOUNT,NOW,NOW.plusSeconds(600)));
            expected = ErrorCode.FORBIDDEN;
        } else if (scenario.equals("config-location")) {
            ReflectionTestUtils.setField(ticket,"bucket","other-bucket");
            // A valid receipt for an old location still cannot be newly accepted under changed configuration.
            ReflectionTestUtils.setField(promotion,"bucket","other-bucket");
        } else {
            completed();
            String field = switch(scenario) {
                case "ticket" -> "ticketId";
                case "receipt-owner" -> "uploaderId";
                case "receipt-family" -> "familyId";
                case "receipt-response" -> "responseId";
                default -> "bucket";
            };
            ReflectionTestUtils.setField(promotion, field, field.equals("bucket") ? "other-bucket" : UUID.randomUUID());
        }
        error(principal(), ticket.getId(), promotion, expected);
        verifyNoInteractions(assets, locations, audits);
    }

    @ParameterizedTest @ValueSource(strings={"null-id","missing-ticket","missing-proof","expired","backwards","identity-before-ticket","identity-future","policy-future","cap"})
    void rejectsInvalidPendingAcceptanceWithoutPersistence(String scenario) {
        UUID id = ticket.getId(); PromotedAudio proof = promotion;
        switch(scenario) {
            case "null-id" -> id = null;
            case "missing-ticket" -> when(tickets.lockCurrent(id)).thenReturn(Optional.empty());
            case "missing-proof" -> proof = null;
            case "expired" -> currentTime = ticket.getExpiresAt();
            case "backwards" -> currentTime = ticket.getCreatedAt().minusNanos(1);
            case "identity-before-ticket" -> proof = promote(ticket, AudioAsset.newIdentity(ticket.getCreatedAt().minusNanos(1)));
            case "identity-future" -> proof = promote(ticket, AudioAsset.newIdentity(NOW.plusNanos(1)));
            case "policy-future" -> when(policies.lockCurrent()).thenReturn(Optional.of(new AudioUploadPolicy(20971520,actor,NOW.plusNanos(1))));
            case "cap" -> when(policies.lockCurrent()).thenReturn(Optional.of(new AudioUploadPolicy(1,actor,NOW)));
            default -> throw new AssertionError(scenario);
        }
        var expected = switch(scenario) {
            case "null-id","missing-proof" -> ErrorCode.INVALID_REQUEST;
            case "missing-ticket" -> ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND;
            case "expired" -> ErrorCode.AUDIO_UPLOAD_EXPIRED;
            case "cap" -> ErrorCode.AUDIO_FILE_TOO_LARGE;
            default -> ErrorCode.CONCURRENT_MODIFICATION;
        };
        error(principal(), id, proof, expected);
        verifyNoInteractions(assets, locations, audits); verify(policies, never()).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(strings={"policy-wait","asset-wait","family-wait","backwards-after-insert"})
    void rechecksAuthoritativeTimeAfterDatabaseWaits(String scenario) {
        if (scenario.equals("policy-wait")) when(policies.saveAndFlush(any())).thenAnswer(call -> {
            currentTime = ticket.getExpiresAt(); return call.getArgument(0);
        });
        else when(assets.saveAndFlush(any())).thenAnswer(call -> {
            currentTime = switch(scenario) {
                case "family-wait" -> family.getExpiresAt();
                case "backwards-after-insert" -> NOW.minusSeconds(2);
                default -> ticket.getExpiresAt();
            }; return call.getArgument(0);
        });
        var expected = switch(scenario) {
            case "family-wait" -> ErrorCode.FORBIDDEN;
            case "backwards-after-insert" -> ErrorCode.CONCURRENT_MODIFICATION;
            default -> ErrorCode.AUDIO_UPLOAD_EXPIRED;
        };
        error(principal(),ticket.getId(),promotion,expected);
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest @ValueSource(strings={"23505","23503"})
    void defaultPolicyInsertRaceMapsOnlyUniqueViolation(String state) {
        var failure = new DataIntegrityViolationException("fixture",new SQLException("fixture",state));
        when(policies.saveAndFlush(any())).thenThrow(failure);
        if (state.equals("23505")) error(principal(),ticket.getId(),promotion,ErrorCode.CONCURRENT_MODIFICATION);
        else assertThatThrownBy(() -> service().accept(principal(),ticket.getId(),promotion)).isSameAs(failure);
        verifyNoInteractions(assets, locations, audits);
    }

    @ParameterizedTest @ValueSource(strings={"anonymous","guest","unlinked","missing-account","locked","demoted","foreign-family","missing-family","guest-family","revoked","expired"})
    void currentAdminAndFamilyAreRequiredBeforeReplay(String scenario) {
        var input = principal();
        switch(scenario) {
            case "anonymous" -> input = null;
            case "guest" -> input = new PlayerPrincipal(player.getId(),PrincipalType.GUEST,null,family.getId(),AccountRole.PLAYER);
            case "unlinked" -> ReflectionTestUtils.setField(player,"account",null);
            case "missing-account" -> when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.empty());
            case "locked" -> actor.changeStatus(AccountStatus.LOCKED,NOW);
            case "demoted" -> ReflectionTestUtils.setField(actor,"role",AccountRole.PLAYER);
            case "foreign-family" -> when(sessions.findFamilyIds(player.getId())).thenReturn(List.of());
            case "missing-family" -> when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.empty());
            case "guest-family" -> ReflectionTestUtils.setField(family,"principalType",PrincipalType.GUEST);
            case "revoked" -> family.revoke(NOW);
            case "expired" -> currentTime = family.getExpiresAt();
            default -> throw new AssertionError(scenario);
        }
        error(input,ticket.getId(),promotion,scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(tickets, policies, assets, locations, audits);
    }

    @ParameterizedTest @ValueSource(longs={0,1251,41943040})
    void preparationReturnsOnlyCurrentBoundedCapAndTicketWithoutSeeding(long limit) {
        if (limit > 0) when(policies.lockCurrent()).thenReturn(Optional.of(new AudioUploadPolicy(limit,actor,NOW.minusSeconds(1))));
        var prepared = service().prepare(principal(),ticket.getId());
        assertThat(prepared.ticket()).isSameAs(ticket);
        assertThat(prepared.completed()).isNull();
        assertThat(prepared.validationMaxBytes()).isEqualTo(limit == 0 ? 20971520 : Math.min(limit,properties().serverMaxBytes()));
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
        verify(policies,never()).saveAndFlush(any()); verifyNoInteractions(assets,locations,audits);
    }

    @Test void preparationReplaysCompletedReceiptWithoutHandingOutAStorageTicket() {
        completed();
        var prepared = service().prepare(principal(),ticket.getId());
        assertThat(prepared.ticket()).isNull(); assertThat(prepared.validationMaxBytes()).isZero();
        assertThat(prepared.completed().assetId()).isEqualTo(promotion.identity().id());
        assertThat(prepared.completed().replayed()).isTrue();
        verify(policies,never()).saveAndFlush(any()); verifyNoInteractions(assets,locations,audits);
    }

    @ParameterizedTest @ValueSource(strings={"missing-ticket","foreign-family","expired","location","policy-future"})
    void preparationRejectsInvalidSnapshotBeforeRemoteHandoff(String scenario) {
        switch(scenario) {
            case "missing-ticket" -> when(tickets.lockCurrent(ticket.getId())).thenReturn(Optional.empty());
            case "foreign-family" -> ReflectionTestUtils.setField(ticket,"authSession",new AuthSession(player,PrincipalType.ACCOUNT,NOW,NOW.plusSeconds(60)));
            case "expired" -> currentTime = ticket.getExpiresAt();
            case "location" -> ReflectionTestUtils.setField(ticket,"bucket","other-bucket");
            case "policy-future" -> when(policies.lockCurrent()).thenReturn(Optional.of(new AudioUploadPolicy(20971520,actor,NOW.plusNanos(1))));
            default -> throw new AssertionError(scenario);
        }
        var expected = switch(scenario) {
            case "missing-ticket" -> ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND;
            case "foreign-family" -> ErrorCode.FORBIDDEN;
            case "expired" -> ErrorCode.AUDIO_UPLOAD_EXPIRED;
            case "location" -> ErrorCode.AUDIO_UPLOAD_CONFLICT;
            default -> ErrorCode.CONCURRENT_MODIFICATION;
        };
        var error = catchThrowableOfType(AppException.class,() -> service().prepare(principal(),ticket.getId()));
        assertThat(error.getErrorCode()).isEqualTo(expected);
        verify(policies,never()).saveAndFlush(any()); verifyNoInteractions(assets,locations,audits);
    }

    @Test void expiredCleanupPreparationRecordsOnlySafeAuditIntent() {
        currentTime = ticket.getExpiresAt();
        var prepared = service().prepareStagingCleanup(principal(),ticket.getId());
        assertThat(prepared).isSameAs(ticket);
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
        var audit = ArgumentCaptor.forClass(com.whoisthegambleking.backend.entity.AdminAuditLog.class);
        verify(audits).save(audit.capture());
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"action")).isEqualTo("AUDIO_STAGING_CLEANUP_REQUESTED");
        assertThat(ReflectionTestUtils.getField(audit.getValue(),"targetId")).isEqualTo(ticket.getId().toString());
        verifyNoInteractions(policies,assets,locations);
    }

    @ParameterizedTest @ValueSource(strings={"null-id","missing","active","location"})
    void invalidCleanupPreparationCannotAuditOrChangeBusinessState(String scenario) {
        UUID id = ticket.getId(); currentTime = ticket.getExpiresAt();
        switch(scenario) {
            case "null-id" -> id = null;
            case "missing" -> when(tickets.lockCurrent(id)).thenReturn(Optional.empty());
            case "active" -> currentTime = ticket.getExpiresAt().minusNanos(1);
            default -> ReflectionTestUtils.setField(ticket,"bucket","foreign-bucket");
        }
        var selected = id;
        var expected = switch(scenario) {
            case "null-id" -> ErrorCode.INVALID_REQUEST;
            case "missing" -> ErrorCode.AUDIO_UPLOAD_TICKET_NOT_FOUND;
            case "active" -> ErrorCode.AUDIO_UPLOAD_NOT_EXPIRED;
            default -> ErrorCode.AUDIO_UPLOAD_CONFLICT;
        };
        var failure = catchThrowableOfType(AppException.class,() -> service().prepareStagingCleanup(principal(),selected));
        assertThat(failure.getErrorCode()).isEqualTo(expected);
        assertThat(ticket.getStatus()).isEqualTo(AudioUploadTicketStatus.PENDING);
        verifyNoInteractions(policies,assets,locations,audits);
    }

    private void error(PlayerPrincipal principal, UUID id, PromotedAudio proof, ErrorCode code) {
        var error = catchThrowableOfType(AppException.class, () -> service().accept(principal,id,proof));
        assertThat(error.getErrorCode()).isEqualTo(code);
    }
}
