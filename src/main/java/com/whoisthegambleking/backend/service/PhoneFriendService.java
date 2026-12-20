package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.PhoneFriendResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GamePhoneFriendUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PhoneFriendMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePhoneFriendUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/** Owned first use and immutable replay. HTTP/current metadata and playback are separate checkpoints. */
@Service
public class PhoneFriendService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GamePhoneFriendUseRepository uses;
    private final GameFiftyFiftyUseRepository fifties;
    private final AdvisorRepository advisors;
    private final AdvisorResponseRepository responses;
    private final PhoneFriendSelectionService selection;
    private final PhoneFriendMapper mapper;
    private final GameReconciliationService reconciliation;
    private final Clock clock;

    public PhoneFriendService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GamePhoneFriendUseRepository uses, GameFiftyFiftyUseRepository fifties, AdvisorRepository advisors,
            AdvisorResponseRepository responses, PhoneFriendSelectionService selection, PhoneFriendMapper mapper,
            GameReconciliationService reconciliation, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.uses = uses;
        this.fifties = fifties;
        this.advisors = advisors;
        this.responses = responses;
        this.selection = selection;
        this.mapper = mapper;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    @Transactional
    public PhoneFriendResponse use(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number) {
        if (sessionId == null || requestId == null || number < 1 || number > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(sessionId, requestId);
        if (previous.isPresent()) {
            var receipt = previous.get();
            if (receipt.getAction() != GamePresentationAction.PHONE_A_FRIEND
                    || !Integer.valueOf(number).equals(receipt.getQuestionNumber())) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            var saved = uses.findBySessionIdAndPlayerId(sessionId, principal.playerId())
                    .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
            return originalLocked(game, saved, receipt, owned.now());
        }
        if (game.getActivePlayerId() == null || !Integer.valueOf(number).equals(game.getCurrentQuestionNumber())
                || (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE && game.getPhase() != GameSessionPhase.PRESENTING)) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        reconciliation.activatePresentationIfDue(game, owned.now());
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        requireWindow(owned, owned.now());
        if (uses.findBySessionIdAndPlayerId(sessionId, principal.playerId()).isPresent()) {
            throw new AppException(ErrorCode.GAME_LIFELINE_ALREADY_USED);
        }
        if (commands.findLatestRecordedAtBySessionId(sessionId).filter(time -> owned.now().isBefore(time)).isPresent()) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var key = games.findCurrentAnswerKeyByIdAndPlayerId(sessionId, principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var question = games.findQuestionByNumberAndPlayerId(sessionId, principal.playerId(), number)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        if (key.questionNumber() != number || !key.questionVersionId().equals(question.questionVersionId())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var fifty = fifties.findBySessionIdAndPlayerId(sessionId, principal.playerId()).orElse(null);
        List<String> eliminated = List.of();
        if (fifty != null) {
            if (fifty.isTimerEnabled() != game.isTimerEnabled() || owned.now().isBefore(fifty.getUsedAt())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            if (fifty.getQuestionNumber() == number) {
                if (!key.questionVersionId().equals(fifty.getQuestionVersionId())) throw new AppException(ErrorCode.INTERNAL_ERROR);
                eliminated = List.of(fifty.getEliminatedOptionOne(), fifty.getEliminatedOptionTwo());
            }
        }
        var option = selection.selectSuggestedOption(question.tier(), key.correctOption(), eliminated);
        var candidates = responses.findEligible(key.questionVersionId(), AdvisorResponseRole.PHONE_A_FRIEND,
                option, PageRequest.of(0, 1));
        if (candidates.isEmpty()) throw unavailable();
        var candidate = candidates.getFirst();
        // Same order as audio review: advisor then response, and refresh both after lock waits.
        var advisor = advisors.lockCurrent(candidate.getAdvisor().getId()).orElseThrow(this::unavailable);
        var response = responses.lockCurrent(candidate.getId()).orElseThrow(this::unavailable);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        requireWindow(owned, now);
        if (!advisor.isEnabled() || response.getStatus() != AdvisorResponseStatus.APPROVED
                || !response.getAdvisor().getId().equals(advisor.getId())
                || !response.getQuestionVersion().getId().equals(key.questionVersionId())
                || response.getRole() != AdvisorResponseRole.PHONE_A_FRIEND || !response.getSuggestedOption().equals(option)
                || response.getApprovedAt() == null || now.isBefore(response.getApprovedAt())
                || now.isBefore(response.getUpdatedAt()) || now.isBefore(advisor.getUpdatedAt())) {
            throw unavailable();
        }
        var use = new GamePhoneFriendUse(game, key.questionVersionId(), response, now);
        game.extendPhoneFriendDeadline();
        uses.insert(use);
        games.flush();
        var receipt = GamePresentationCommand.phoneFriend(game, requestId, use);
        commands.insert(receipt);
        games.flush();
        return mapper.toResponse(use, response, receipt);
    }

    /** Caller already authorized and holds the session lock. Does not reconcile or extend. */
    PhoneFriendResponse currentLocked(GameSession game, Instant now) {
        var saved = uses.findBySessionIdAndPlayerId(game.getId(), game.getPlayer().getId()).orElse(null);
        if (saved == null) return null;
        var receipt = commands.findPhoneFriendBySessionId(game.getId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        return originalLocked(game, saved, receipt, now);
    }

    private PhoneFriendResponse originalLocked(GameSession game, GamePhoneFriendUse saved,
            GamePresentationCommand receipt, Instant now) {
        if (receipt.getAction() != GamePresentationAction.PHONE_A_FRIEND
                || !game.getId().equals(saved.getSessionId()) || !game.getId().equals(receipt.getSessionId())
                || !Integer.valueOf(saved.getQuestionNumber()).equals(receipt.getQuestionNumber())
                || !saved.getId().equals(receipt.getPhoneFriendId())
                || saved.isTimerEnabled() != game.isTimerEnabled()
                || !Boolean.valueOf(saved.isTimerEnabled()).equals(receipt.getTimerEnabled())
                || !saved.getUsedAt().equals(receipt.getRecordedAt()) || now.isBefore(saved.getUsedAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var response = responses.findById(saved.getResponseId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        if (!response.getAdvisor().getId().equals(saved.getAdvisorId())
                || !response.getQuestionVersion().getId().equals(saved.getQuestionVersionId())
                || response.getRole() != AdvisorResponseRole.PHONE_A_FRIEND
                || !response.getSuggestedOption().equals(saved.getSuggestedOption())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        // Published content bindings/text are immutable; later disable cannot rewrite old receipts.
        return mapper.toResponse(saved, response, receipt);
    }

    private void requireWindow(OwnedGame owned, Instant now) {
        if (!owned.family().isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (now.isBefore(owned.now()) || now.isBefore(owned.game().getAnswerStartedAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (owned.game().isTimerEnabled() && !now.isBefore(owned.game().getExpiresAt())) {
            throw new AppException(ErrorCode.GAME_ANSWER_EXPIRED);
        }
    }

    private AppException unavailable() { return new AppException(ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE); }

    OwnedGame lockOwned(PlayerPrincipal principal, UUID sessionId) {
        if (sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var player = identities.lock(principal);
        if (player.getAccount() != null && player.getAccount().getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (family.getPrincipalType() != principal.principalType() || !family.isActive(clock.instant())) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        var game = games.lockCurrentByIdAndPlayerId(sessionId, player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_NOT_FOUND));
        var now = clock.instant();
        if (!family.isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        return new OwnedGame(game, family, now.truncatedTo(ChronoUnit.MICROS));
    }

    record OwnedGame(GameSession game, AuthSession family, Instant now) {}
}
