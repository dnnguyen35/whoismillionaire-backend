package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.QuestionReportRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionReportEncounter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QuestionReportServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-12T04:00:00Z");
    private static final UUID GAME = new UUID(0, 1);
    private static final UUID REQUEST = new UUID(0, 2);
    private static final UUID VERSION = new UUID(0, 3);
    private static final UUID OPENING = new UUID(0, 4);
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final GameSessionRepository games = mock(GameSessionRepository.class);
    private final GamePresentationCommandRepository commands = mock(GamePresentationCommandRepository.class);
    private final QuestionReportRepository reports = mock(QuestionReportRepository.class);
    private final GameSession game = mock(GameSession.class);
    private final Player player = new Player("Reporter", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);

    @BeforeEach void eligible() {
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(games.lockCurrentByIdAndPlayerId(any(), eq(player.getId()))).thenReturn(Optional.of(game));
        when(game.getCreatedAt()).thenReturn(NOW.minusSeconds(10));
        when(reports.findEncounter(any(), anyInt(), eq(player.getId()))).thenReturn(Optional.of(new QuestionReportEncounter(OPENING, VERSION)));
        when(commands.findLatestRecordedAtBySessionId(any())).thenReturn(Optional.of(NOW.minusSeconds(2)));
    }

    private QuestionReportService service(Clock clock) {
        return new QuestionReportService(identities, families, credentials, games, commands, reports, clock);
    }
    private QuestionReportService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
        verify(reports, never()).insert(any());
    }
    private QuestionReport saved() {
        var saved = new QuestionReport(player.getId(), GAME, 1, VERSION, OPENING, REQUEST, "Check wording", NOW.minusSeconds(1));
        when(reports.findByPlayerIdAndRequestId(player.getId(), REQUEST)).thenReturn(Optional.of(saved));
        when(reports.lockCurrent(saved.getId())).thenReturn(Optional.of(saved));
        return saved;
    }

    @Test void createsNormalizedReportAtBoundaryWithServerVersionAndClockUuid() {
        String text = "x".repeat(1998) + "\nZ";
        var result = service().submit(principal, GAME, REQUEST, 1, text);
        assertThat(result.created()).isTrue();
        var report = result.report();
        assertThat(report.getPlayerId()).isEqualTo(player.getId()); assertThat(report.getSessionId()).isEqualTo(GAME);
        assertThat(report.getQuestionVersionId()).isEqualTo(VERSION); assertThat(report.getEncounterCommandId()).isEqualTo(OPENING);
        assertThat(report.getDescription()).isEqualTo(text); assertThat(report.getStatus()).isEqualTo(QuestionReportStatus.OPEN);
        assertThat(report.getCreatedAt()).isEqualTo(NOW); assertThat(report.getId().version()).isEqualTo(7);
        assertThat(report.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        verify(reports).insert(report);
    }

    @Test void normalizesOuterUnicodeWhitespaceAndPreservesInternalNewline() {
        var result = service().submit(principal, GAME, REQUEST, 1, "\u2003Check\nwording\u2003");
        assertThat(result.report().getDescription()).isEqualTo("Check\nwording");
    }

    @Test void exactReplayReturnsRefreshedReviewedReportWithoutInsertOrDuplicateCheck() {
        var original = saved();
        var refreshed = new QuestionReport(player.getId(), GAME, 1, VERSION, OPENING, REQUEST, "Check wording", NOW.minusSeconds(1));
        ReflectionTestUtils.setField(refreshed, "status", QuestionReportStatus.RESOLVED);
        when(reports.lockCurrent(original.getId())).thenReturn(Optional.of(refreshed));
        var result = service().submit(principal, GAME, REQUEST, 1, "  Check wording  ");
        assertThat(result.created()).isFalse(); assertThat(result.report()).isSameAs(refreshed);
        assertThat(result.report().getStatus()).isEqualTo(QuestionReportStatus.RESOLVED);
        verify(reports, never()).insert(any()); verify(reports, never()).findByPlayerIdAndQuestionVersionId(any(), any());
    }

    @ParameterizedTest @ValueSource(strings = {"session", "number", "description"})
    void changedRequestPayloadConflictsAfterEncounterAuthorization(String field) {
        saved();
        error(() -> service().submit(principal, field.equals("session") ? new UUID(0, 9) : GAME, REQUEST,
                field.equals("number") ? 2 : 1, field.equals("description") ? "Changed" : "Check wording"), ErrorCode.REQUEST_ID_CONFLICT);
    }

    @Test void differentRequestForReportedVersionConflicts() {
        when(reports.findByPlayerIdAndQuestionVersionId(player.getId(), VERSION)).thenReturn(Optional.of(
                new QuestionReport(player.getId(), GAME, 1, VERSION, OPENING, new UUID(0, 5), "Earlier", NOW.minusSeconds(1))));
        error(() -> service().submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.QUESTION_ALREADY_REPORTED);
    }

    @ParameterizedTest @ValueSource(strings = {"session", "request", "low", "high", "null", "blank", "long"})
    void invalidServiceInputIsRejectedBeforePersistence(String field) {
        String text = switch (field) { case "null" -> null; case "blank" -> "\u2003\t"; case "long" -> "😀".repeat(1001); default -> "Check"; };
        error(() -> service().submit(principal, field.equals("session") ? null : GAME,
                field.equals("request") ? null : REQUEST, field.equals("low") ? 0 : field.equals("high") ? 101 : 1, text), ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(identities, families, credentials, games);
    }

    @Test void missingIdentityCannotReachReplay() {
        when(identities.lock(null)).thenThrow(new AppException(ErrorCode.UNAUTHENTICATED));
        error(() -> service().submit(null, GAME, REQUEST, 1, "Check"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(reports);
    }

    @Test void lockedAccountCannotReachReplay() {
        var account = new Account("report@test.invalid", "hash", AccountRole.PLAYER, NOW.minusSeconds(30));
        ReflectionTestUtils.setField(account, "status", AccountStatus.LOCKED); player.linkAccount(account, NOW);
        error(() -> service().submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.FORBIDDEN);
        verifyNoInteractions(families, credentials, reports);
    }

    @ParameterizedTest @ValueSource(strings = {"discovery", "lock", "kind", "revoked", "expiry"})
    void missingOrIneligibleFamilyCannotReadEncounterOrReplay(String reason) {
        if (reason.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (reason.equals("lock")) when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (reason.equals("kind")) ReflectionTestUtils.setField(family, "principalType", PrincipalType.ACCOUNT);
        if (reason.equals("revoked")) family.revoke(NOW);
        Clock clock = Clock.fixed(reason.equals("expiry") ? family.getExpiresAt() : NOW, ZoneOffset.UTC);
        error(() -> service(clock).submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(games, reports);
    }

    @Test void foreignOrMissingGameIsHiddenBeforeRequestLookup() {
        when(games.lockCurrentByIdAndPlayerId(GAME, player.getId())).thenReturn(Optional.empty());
        error(() -> service().submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.GAME_SESSION_NOT_FOUND);
        verifyNoInteractions(reports);
    }

    @Test void unopenedQuestionCannotReachExistingRequestLookup() {
        when(reports.findEncounter(GAME, 1, player.getId())).thenReturn(Optional.empty());
        error(() -> service().submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.QUESTION_NOT_ENCOUNTERED);
        verify(reports, never()).findByPlayerIdAndRequestId(any(), any());
    }

    @Test void clockBeforeLastCommittedGameCommandCannotCreateReport() {
        when(commands.findLatestRecordedAtBySessionId(GAME)).thenReturn(Optional.of(NOW.plusSeconds(1)));
        error(() -> service().submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.INTERNAL_ERROR);
    }

    @Test void expiredAfterGameLockCannotReachEncounter() {
        Clock clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).submit(principal, GAME, REQUEST, 1, "Check"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(reports);
    }

    @Test void replayChecksTimeOfCommittedReview() {
        var saved = saved(); ReflectionTestUtils.setField(saved, "reviewedAt", NOW.plusSeconds(1));
        error(() -> service().submit(principal, GAME, REQUEST, 1, "Check wording"), ErrorCode.INTERNAL_ERROR);
    }

    @Test void familyExpiryAfterFlushRejectsReturn() {
        Clock clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW, family.getExpiresAt());
        var failure = catchThrowableOfType(AppException.class, () -> service(clock).submit(principal, GAME, REQUEST, 1, "Check"));
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.UNAUTHENTICATED);
        // Real transaction rollback of this flushed insert is verified separately with H2.
        verify(reports).insert(any());
    }

    @Test void backwardClockAfterFlushRejectsReturn() {
        Clock clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW, NOW.minusNanos(1));
        var failure = catchThrowableOfType(AppException.class, () -> service(clock).submit(principal, GAME, REQUEST, 1, "Check"));
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
}
