package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.QuestionReportRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class QuestionReportService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final QuestionReportRepository reports;
    private final Clock clock;

    public QuestionReportService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games,
            GamePresentationCommandRepository commands, QuestionReportRepository reports, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.reports = reports;
        this.clock = clock;
    }

    @Transactional
    public Submission submit(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number, String description) {
        if (sessionId == null || requestId == null || number < 1 || number > 100
                || description == null || description.length() > 2000 || description.isBlank()) {
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }
        String normalized = description.strip();
        var player = identities.lock(principal);
        if (player.getAccount() != null && player.getAccount().getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        Instant authorizedAt = clock.instant();
        requireActive(family, principal, authorizedAt);
        var game = games.lockCurrentByIdAndPlayerId(sessionId, player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_NOT_FOUND));
        Instant now = clock.instant();
        requireActive(family, principal, now);
        requireNotBefore(now, authorizedAt);
        var encounter = reports.findEncounter(sessionId, number, player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.QUESTION_NOT_ENCOUNTERED));
        requireGameTime(game, now);
        commands.findLatestRecordedAtBySessionId(sessionId).ifPresent(at -> requireNotBefore(now, at));

        var previous = reports.findByPlayerIdAndRequestId(player.getId(), requestId);
        if (previous.isPresent()) {
            // Refresh under lock: a caller may have preloaded this report before moderation committed.
            var saved = reports.lockCurrent(previous.get().getId())
                    .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
            Instant replayAt = clock.instant();
            requireActive(family, principal, replayAt);
            requireNotBefore(replayAt, now);
            requireNotBefore(replayAt, saved.getCreatedAt());
            requireNotBefore(replayAt, saved.getReviewedAt());
            if (!saved.getSessionId().equals(sessionId) || saved.getQuestionNumber() != number
                    || !saved.getDescription().equals(normalized)) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            finish(family, principal, replayAt);
            return new Submission(saved, false);
        }
        // Player-first identity locking serializes submissions across all the player's games.
        if (reports.findByPlayerIdAndQuestionVersionId(player.getId(), encounter.questionVersionId()).isPresent()) {
            throw new AppException(ErrorCode.QUESTION_ALREADY_REPORTED);
        }
        var report = new QuestionReport(player.getId(), sessionId, number, encounter.questionVersionId(),
                encounter.commandId(), requestId, normalized, now.truncatedTo(ChronoUnit.MICROS));
        reports.insert(report);
        reports.flush();
        finish(family, principal, now);
        return new Submission(report, true);
    }

    private void finish(AuthSession family, PlayerPrincipal principal, Instant previous) {
        Instant after = clock.instant();
        requireActive(family, principal, after);
        requireNotBefore(after, previous);
    }

    private void requireActive(AuthSession family, PlayerPrincipal principal, Instant now) {
        if (family.getPrincipalType() != principal.principalType() || !family.isActive(now)) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
    }

    private void requireGameTime(GameSession game, Instant now) {
        requireNotBefore(now, game.getCreatedAt());
        requireNotBefore(now, game.getPresentedAt());
        requireNotBefore(now, game.getAnswerStartedAt());
        requireNotBefore(now, game.getLastAnsweredAt());
        requireNotBefore(now, game.getFinishedAt());
    }

    private void requireNotBefore(Instant now, Instant previous) {
        if (previous != null && now.isBefore(previous)) throw new AppException(ErrorCode.INTERNAL_ERROR);
    }

    /** Internal result only. HTTP must map the report inside a service transaction before exposure. */
    public record Submission(QuestionReport report, boolean created) {}
}
