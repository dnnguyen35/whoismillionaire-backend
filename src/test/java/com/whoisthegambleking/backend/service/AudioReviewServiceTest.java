package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AudioAssetMapper;
import com.whoisthegambleking.backend.mapper.AudioPublicationMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioPublicationRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioReviewServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AdvisorRepository advisors;
    @Mock private AdvisorResponseRepository responses;
    @Mock private AudioAssetRepository assets;
    @Mock private AudioAssetLocationRepository locations;
    @Mock private AudioPublicationRepository publications;
    @Mock private AdminAuditLogRepository audits;
    @Mock private Clock clock;
    private final Account actor=new Account("review@example.test","fixture",AccountRole.ADMIN,NOW.minusSeconds(60));
    private final Player player=new Player("Reviewer",AvatarCode.AVATAR_01,NOW.minusSeconds(60));
    private final AuthSession family=new AuthSession(player,PrincipalType.ACCOUNT,NOW.minusSeconds(60),NOW.plusSeconds(600));
    private final Advisor advisor=new Advisor("Advisor",NOW.minusSeconds(60));
    private final AdvisorResponse response=mock(AdvisorResponse.class);
    private final AtomicReference<AudioPublication> selection=new AtomicReference<>();
    private AudioAsset asset;
    private AudioAssetLocation location;
    private PlayerPrincipal principal;
    private Instant now=NOW;
    private AudioReviewService service;

    @BeforeEach void fixture() {
        player.linkAccount(actor,NOW.minusSeconds(60));
        principal=new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,actor.getId(),family.getId(),AccountRole.ADMIN);
        lenient().when(response.getId()).thenReturn(UUID.randomUUID());
        lenient().when(response.getAdvisor()).thenReturn(advisor);
        lenient().when(response.getStatus()).thenReturn(AdvisorResponseStatus.APPROVED);
        lenient().when(response.getUpdatedAt()).thenReturn(NOW.minusSeconds(30));
        asset=new AudioAsset(response,mock(AudioUploadPolicy.class),1251,20971520,79,"a".repeat(64),actor,NOW.minusSeconds(10));
        location=new AudioAssetLocation(asset,ENDPOINT,BUCKET);
        lenient().when(clock.instant()).thenAnswer(call -> now);
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.of(family));
        lenient().when(assets.findById(asset.getId())).thenReturn(Optional.of(asset));
        lenient().when(assets.lockCurrent(asset.getId())).thenReturn(Optional.of(asset));
        lenient().when(responses.findById(response.getId())).thenReturn(Optional.of(response));
        lenient().when(responses.lockCurrent(response.getId())).thenReturn(Optional.of(response));
        lenient().when(advisors.lockCurrent(advisor.getId())).thenReturn(Optional.of(advisor));
        lenient().when(locations.findById(asset.getId())).thenReturn(Optional.of(location));
        lenient().when(publications.lockCurrent(response.getId())).thenAnswer(call -> Optional.ofNullable(selection.get()));
        lenient().when(publications.saveAndFlush(any())).thenAnswer(call -> { AudioPublication saved=call.getArgument(0); selection.set(saved); return saved; });
        lenient().when(publications.findEligibleAsset(any(),any(),any(),any())).thenAnswer(call ->
                selection.get()==null || selection.get().getAsset()==null ? Optional.empty() : Optional.of(selection.get().getAsset()));
        service=new AudioReviewService(identities,sessions,advisors,responses,assets,locations,publications,audits,
                Mappers.getMapper(AudioAssetMapper.class),Mappers.getMapper(AudioPublicationMapper.class),properties(),clock);
    }

    @Test void approvesAndSelectsMeasuredAssetWithoutChangingAcceptedMetadata() {
        var result=service.approve(principal,asset.getId(),0L,0L);
        assertThat(result.asset().status()).isEqualTo(AudioAssetStatus.APPROVED);
        assertThat(result.asset().approvedByAccountId()).isEqualTo(actor.getId());
        assertThat(result.asset().approvedAt()).isEqualTo(NOW);
        assertThat(result.asset().byteSize()).isEqualTo(1251); assertThat(result.asset().contentSha256()).isEqualTo("a".repeat(64));
        assertThat(result.publication().assetId()).isEqualTo(asset.getId()); assertThat(result.publication().eligible()).isTrue();
        assertThat(selection.get().getAdvisorResponse()).isSameAs(response);
        assertThat(org.mockito.Mockito.mockingDetails(audits).getInvocations()).hasSize(2);
    }

    @Test void reselectingApprovedHistoryKeepsOriginalApprovalAndCurrentNoopHasNoAudit() {
        asset.approve(actor,NOW.minusSeconds(4));
        selection.set(new AudioPublication(response,actor,NOW.minusSeconds(5)));
        var result=service.approve(principal,asset.getId(),0L,0L);
        assertThat(result.asset().approvedAt()).isEqualTo(NOW.minusSeconds(4));
        assertThat(result.publication().assetId()).isEqualTo(asset.getId());
        clearInvocations(audits); now=NOW.plusSeconds(60);
        var noop=service.approve(principal,asset.getId(),0L,0L);
        assertThat(noop.asset()).isEqualTo(result.asset()); assertThat(noop.publication()).isEqualTo(result.publication());
        verifyNoInteractions(audits);
    }

    @Test void disablingCurrentClearsSelectionAndPreservesApprovalHistory() {
        current();
        var result=service.disable(principal,asset.getId(),0L,0L);
        assertThat(result.asset().status()).isEqualTo(AudioAssetStatus.DISABLED);
        assertThat(result.asset().approvedAt()).isEqualTo(NOW.minusSeconds(4));
        assertThat(result.publication().assetId()).isNull(); assertThat(result.publication().eligible()).isFalse();
        assertThat(selection.get().getAsset()).isNull();
    }

    @Test void disablingHistoricalAssetDoesNotClearAnotherCurrentAsset() {
        current();
        var other=new AudioAsset(response,mock(AudioUploadPolicy.class),1,20,1,"b".repeat(64),actor,NOW.minusSeconds(9));
        other.approve(actor,NOW.minusSeconds(3)); selection.get().publish(other,actor,NOW.minusSeconds(2));
        var result=service.disable(principal,asset.getId(),0L,0L);
        assertThat(result.asset().status()).isEqualTo(AudioAssetStatus.DISABLED);
        assertThat(result.publication().assetId()).isEqualTo(other.getId());
        assertThat(selection.get().getUpdatedAt()).isEqualTo(NOW.minusSeconds(2));
    }

    @Test void disableDraftDoesNotSeedSelectionAndRepeatedDisableIsNoop() {
        var disabled=service.disable(principal,asset.getId(),0L,0L);
        assertThat(disabled.asset().status()).isEqualTo(AudioAssetStatus.DISABLED); assertThat(disabled.publication().revision()).isZero();
        assertThat(disabled.publication().assetId()).isNull(); clearInvocations(audits);
        assertThat(service.disable(principal,asset.getId(),0L,0L)).isEqualTo(disabled);
        verify(publications,never()).saveAndFlush(any()); verifyNoInteractions(audits);
    }

    @Test void missingSelectionReturnsNoAudioWithoutSelectingByApprovalTime() {
        var result=service.current(principal,response.getId());
        assertThat(result.advisorResponseId()).isEqualTo(response.getId()); assertThat(result.assetId()).isNull();
        assertThat(result.revision()).isZero(); assertThat(result.eligible()).isFalse();
        verifyNoInteractions(audits); verify(publications,never()).saveAndFlush(any());
    }

    @ParameterizedTest @ValueSource(strings={"text-draft","disabled","legacy","location","asset-revision","publication-revision","asset-future","publication-future","missing","disappeared","null-id","null-revision","null-publication"})
    void invalidReviewCannotCreatePublicationOrAudit(String scenario) {
        Long revision=0L,pubRevision=0L; UUID id=asset.getId();
        switch(scenario) {
            case "text-draft" -> when(response.getStatus()).thenReturn(AdvisorResponseStatus.DRAFT);
            case "disabled" -> asset.disable(NOW);
            case "legacy" -> when(locations.findById(id)).thenReturn(Optional.empty());
            case "location" -> ReflectionTestUtils.setField(location,"bucket","foreign-bucket");
            case "asset-revision" -> revision=1L;
            case "publication-revision" -> pubRevision=1L;
            case "asset-future" -> ReflectionTestUtils.setField(asset,"updatedAt",NOW.plusSeconds(1));
            case "publication-future" -> selection.set(new AudioPublication(response,actor,NOW.plusSeconds(1)));
            case "missing" -> id=UUID.randomUUID();
            case "disappeared" -> when(assets.lockCurrent(id)).thenReturn(Optional.empty());
            case "null-id" -> id=null;
            case "null-revision" -> revision=null;
            case "null-publication" -> pubRevision=null;
            default -> throw new AssertionError(scenario);
        }
        var selected=id; var expectedRevision=revision; var expectedPublication=pubRevision;
        var code=switch(scenario) {
            case "text-draft" -> ErrorCode.AUDIO_APPROVAL_REQUIRES_CONTENT;
            case "disabled" -> ErrorCode.AUDIO_REVIEW_STATE_CONFLICT;
            case "legacy","location" -> ErrorCode.AUDIO_LOCATION_UNAVAILABLE;
            case "missing","disappeared" -> ErrorCode.AUDIO_ASSET_NOT_FOUND;
            case "null-id","null-revision","null-publication" -> ErrorCode.INVALID_REQUEST;
            default -> ErrorCode.CONCURRENT_MODIFICATION;
        };
        assertThatThrownBy(() -> service.approve(principal,selected,expectedRevision,expectedPublication))
                .isInstanceOfSatisfying(AppException.class,error -> assertThat(error.getErrorCode()).isEqualTo(code));
        verify(publications,never()).saveAndFlush(any()); verifyNoInteractions(audits);
    }

    @Test void familyExpiryDuringFlushRejectsLateCompletion() {
        doAnswer(call -> { now=family.getExpiresAt(); return null; }).when(publications).flush();
        assertThatThrownBy(() -> service.approve(principal,asset.getId(),0L,0L)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    @ParameterizedTest @ValueSource(strings={"anonymous","guest","missing-player","unlinked","missing-account","locked","demoted","foreign-family","missing-family","guest-family","revoked","expired"})
    void currentAdminIsRequiredBeforeAnyReviewState(String scenario) {
        var input=principal;
        switch(scenario) {
            case "anonymous" -> input=null;
            case "guest" -> input=new PlayerPrincipal(player.getId(),PrincipalType.GUEST,null,family.getId(),AccountRole.PLAYER);
            case "missing-player" -> when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.empty());
            case "unlinked" -> ReflectionTestUtils.setField(player,"account",null);
            case "missing-account" -> when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.empty());
            case "locked" -> actor.changeStatus(AccountStatus.LOCKED,NOW);
            case "demoted" -> ReflectionTestUtils.setField(actor,"role",AccountRole.PLAYER);
            case "foreign-family" -> when(sessions.findFamilyIds(player.getId())).thenReturn(List.of());
            case "missing-family" -> when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.empty());
            case "guest-family" -> ReflectionTestUtils.setField(family,"principalType",PrincipalType.GUEST);
            case "revoked" -> family.revoke(NOW);
            default -> now=family.getExpiresAt();
        }
        var selected=input;
        assertThatThrownBy(() -> service.approve(selected,asset.getId(),0L,0L)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN));
        verifyNoInteractions(assets,locations,publications,audits);
    }

    @Test void queueReturnsBoundedMappedStatusPageWithoutPublicationOrStorageChanges() {
        when(assets.findReviewPage(AudioAssetStatus.DRAFT,response.getId(),0,10))
                .thenReturn(new PageImpl<>(List.of(asset),PageRequest.of(0,10),1));
        var result=service.queue(principal,AudioAssetStatus.DRAFT,response.getId(),0,10);
        assertThat(result.totalElements()).isEqualTo(1); assertThat(result.content()).hasSize(1);
        assertThat(result.content().getFirst().id()).isEqualTo(asset.getId());
        assertThat(result.content().getFirst().status()).isEqualTo(AudioAssetStatus.DRAFT);
        verifyNoInteractions(publications,locations,audits);
    }

    @ParameterizedTest @ValueSource(strings={"status","page","size","response"})
    void queueValidatesFiltersAndExactResponse(String scenario) {
        assertThatThrownBy(() -> service.queue(principal,scenario.equals("status") ? null : AudioAssetStatus.DRAFT,
                scenario.equals("response") ? UUID.randomUUID() : response.getId(),scenario.equals("page") ? 10001 : 0,
                scenario.equals("size") ? 101 : 10)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(scenario.equals("response") ? ErrorCode.ADVISOR_CONTENT_NOT_FOUND : ErrorCode.INVALID_FILTER));
        verifyNoInteractions(publications,locations,audits);
    }

    private void current() {
        asset.approve(actor,NOW.minusSeconds(4));
        var publication=new AudioPublication(response,actor,NOW.minusSeconds(5));
        publication.publish(asset,actor,NOW.minusSeconds(4)); selection.set(publication);
    }
}
