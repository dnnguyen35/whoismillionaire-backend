package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudioAssetMapper;
import com.whoisthegambleking.backend.mapper.AudioUploadTicketMapper;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AudioAdministrationServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AdvisorResponseRepository responses;
    @Mock private AudioAssetRepository assets;
    @Mock private AudioAssetLocationRepository locations;
    @Mock private ObjectProvider<R2AudioStorage> provider;
    @Mock private R2AudioStorage storage;
    private final Account actor = new Account("admin@example.test","fixture",AccountRole.ADMIN,NOW);
    private final Player player = new Player("Administrator",AvatarCode.AVATAR_01,NOW);
    private final AuthSession family = new AuthSession(player,PrincipalType.ACCOUNT,NOW,NOW.plusSeconds(600));
    private final AdvisorResponse response = mock(AdvisorResponse.class);
    private AudioAsset asset;
    private AudioAssetLocation location;
    private PlayerPrincipal principal;
    private AudioAdministrationService service;

    @BeforeEach void fixture() {
        player.linkAccount(actor,NOW);
        principal = new PlayerPrincipal(player.getId(),PrincipalType.ACCOUNT,actor.getId(),family.getId(),AccountRole.ADMIN);
        lenient().when(response.getId()).thenReturn(UUID.randomUUID());
        asset = new AudioAsset(response,new AudioUploadPolicy(20971520,actor,NOW),1251,20971520,79,"a".repeat(64),actor,NOW);
        location = new AudioAssetLocation(asset,ENDPOINT,BUCKET);
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(),player.getId())).thenReturn(Optional.of(family));
        lenient().when(assets.findById(asset.getId())).thenReturn(Optional.of(asset));
        lenient().when(assets.lockCurrent(asset.getId())).thenReturn(Optional.of(asset));
        lenient().when(locations.findById(asset.getId())).thenReturn(Optional.of(location));
        lenient().when(provider.getIfAvailable()).thenReturn(storage);
        lenient().when(storage.presignPreview(location)).thenReturn(new R2AudioStorage.SignedRequest(
                URI.create("https://preview.example.invalid/?signature=private-fixture"),Map.of(),NOW.plusSeconds(60)));
        service = new AudioAdministrationService(identities,sessions,responses,assets,locations,
                Mappers.getMapper(AudioAssetMapper.class),Mappers.getMapper(AudioUploadTicketMapper.class),provider,properties(),Clock.fixed(NOW,ZoneOffset.UTC));
    }

    @Test void metadataAndExactResponsePageExposeMeasuredHistoryWithoutStorageAccess() {
        when(responses.findById(response.getId())).thenReturn(Optional.of(response));
        when(assets.findPage(response.getId(),0,10)).thenReturn(new PageImpl<>(List.of(asset),PageRequest.of(0,10),1));
        var result = service.get(principal,asset.getId());
        assertThat(result.id()).isEqualTo(asset.getId()); assertThat(result.advisorResponseId()).isEqualTo(response.getId());
        assertThat(result.byteSize()).isEqualTo(1251); assertThat(result.acceptedMaxBytes()).isEqualTo(20971520);
        assertThat(result.approvedAt()).isNull(); assertThat(result.uploadedByAccountId()).isEqualTo(actor.getId());
        var page = service.list(principal,response.getId(),0,10);
        assertThat(page.content()).containsExactly(result); assertThat(page.totalElements()).isEqualTo(1);
        verifyNoInteractions(storage,provider,locations);
    }

    @Test void privatePreviewUsesKnownLocationAndRedactsCapability() {
        var signed = service.preview(principal,asset.getId());
        assertThat(signed.url().getHost()).isEqualTo("preview.example.invalid");
        assertThat(signed.expiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(signed.toString()).doesNotContain("signature","private-fixture");
        assertThat(asset.getStatus()).isEqualTo(AudioAssetStatus.DRAFT);
    }

    @ParameterizedTest @ValueSource(strings={"missing","disabled","legacy","foreign-location","storage-disabled","backwards","family-expires"})
    void invalidPreviewNeverReturnsACapability(String scenario) {
        switch(scenario) {
            case "missing" -> when(assets.lockCurrent(asset.getId())).thenReturn(Optional.empty());
            case "disabled" -> ReflectionTestUtils.setField(asset,"status",AudioAssetStatus.DISABLED);
            case "legacy" -> when(locations.findById(asset.getId())).thenReturn(Optional.empty());
            case "foreign-location" -> ReflectionTestUtils.setField(location,"bucket","foreign-bucket");
            case "storage-disabled" -> when(provider.getIfAvailable()).thenReturn(null);
            case "backwards" -> ReflectionTestUtils.setField(asset,"updatedAt",NOW.plusSeconds(1));
            case "family-expires" -> when(storage.presignPreview(location)).thenAnswer(call -> {
                family.revoke(NOW); return new R2AudioStorage.SignedRequest(URI.create("https://preview.example.invalid"),Map.of(),NOW.plusSeconds(60));
            });
            default -> throw new AssertionError(scenario);
        }
        var expected = switch(scenario) {
            case "missing" -> ErrorCode.AUDIO_ASSET_NOT_FOUND;
            case "disabled" -> ErrorCode.AUDIO_ASSET_STATE_CONFLICT;
            case "legacy","foreign-location" -> ErrorCode.AUDIO_LOCATION_UNAVAILABLE;
            case "storage-disabled" -> ErrorCode.AUDIO_STORAGE_UNAVAILABLE;
            case "backwards" -> ErrorCode.CONCURRENT_MODIFICATION;
            default -> ErrorCode.FORBIDDEN;
        };
        assertThatThrownBy(() -> service.preview(principal,asset.getId())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(expected));
        if (!scenario.equals("family-expires")) verify(storage,never()).presignPreview(any());
    }

    @ParameterizedTest @ValueSource(strings={"null-id","missing","page","size","missing-response"})
    void validatesIdsAndBoundedQueries(String scenario) {
        assertThatThrownBy(() -> {
            switch(scenario) {
                case "null-id" -> service.get(principal,null);
                case "missing" -> service.get(principal,UUID.randomUUID());
                case "page" -> service.list(principal,response.getId(),10001,10);
                case "size" -> service.list(principal,response.getId(),0,101);
                default -> service.list(principal,response.getId(),0,10);
            }
        }).isInstanceOfSatisfying(AppException.class,error -> assertThat(error.getErrorCode()).isEqualTo(switch(scenario) {
            case "null-id" -> ErrorCode.INVALID_REQUEST;
            case "missing" -> ErrorCode.AUDIO_ASSET_NOT_FOUND;
            case "page","size" -> ErrorCode.INVALID_FILTER;
            default -> ErrorCode.ADVISOR_CONTENT_NOT_FOUND;
        }));
        verifyNoInteractions(provider,storage);
    }

    @ParameterizedTest @ValueSource(strings={"anonymous","guest","locked","revoked","demoted"})
    void currentAdminEligibilityPrecedesMetadataOrSigning(String scenario) {
        PlayerPrincipal input = principal;
        switch(scenario) {
            case "anonymous" -> input = null;
            case "guest" -> input = new PlayerPrincipal(player.getId(),PrincipalType.GUEST,null,family.getId(),AccountRole.PLAYER);
            case "locked" -> actor.changeStatus(AccountStatus.LOCKED,NOW);
            case "revoked" -> family.revoke(NOW);
            default -> ReflectionTestUtils.setField(actor,"role",AccountRole.PLAYER);
        }
        var selected = input;
        assertThatThrownBy(() -> service.preview(selected,asset.getId())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN));
        verifyNoInteractions(assets,locations,storage,provider);
    }
}
