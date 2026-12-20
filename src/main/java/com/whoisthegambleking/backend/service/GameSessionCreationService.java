package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.GameSessionCreatedResponse;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameSessionMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.repository.QuestionSelectionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.HashSet;
import java.util.UUID;

/** Creation/replay rules shared by internal UUID callers and the safe HTTP response. */
@Service
public class GameSessionCreationService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GameRuleActivationRepository activations;
    private final QuestionSelectionService selection;
    private final QuestionSelectionRepository questions;
    private final Clock clock;
    private final GameSessionMapper mapper;

    public GameSessionCreationService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GameRuleActivationRepository activations,
            QuestionSelectionService selection, QuestionSelectionRepository questions, Clock clock, GameSessionMapper mapper) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.activations = activations;
        this.selection = selection;
        this.questions = questions;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Transactional
    public UUID create(PlayerPrincipal principal, UUID requestId, Boolean timerEnabled) {
        return createSession(principal, requestId, timerEnabled).getId();
    }

    @Transactional
    public GameSessionCreatedResponse createResponse(PlayerPrincipal principal, UUID requestId, Boolean timerEnabled) {
        return mapper.toCreated(createSession(principal, requestId, timerEnabled));
    }

    private GameSession createSession(PlayerPrincipal principal, UUID requestId, Boolean timerEnabled) {
        if (requestId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var player = identities.lock(principal);
        if (player.getAccount() != null && player.getAccount().getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        // Discover ownership before locking, avoiding a lock on another player's auth family.
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (family.getPrincipalType() != principal.principalType() || !family.isActive(clock.instant())) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }

        var previous = games.findByCreateRequestIdAndPlayerId(requestId, player.getId());
        if (previous.isPresent()) {
            var saved = previous.get();
            if (saved.getMode() != GameMode.CHALLENGE || saved.isTimerEnabled() != resolveTiming(timerEnabled, saved.getRuleSet())) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            return saved;
        }
        if (games.findActiveByPlayerId(player.getId()).isPresent()) {
            throw new AppException(ErrorCode.ACTIVE_GAME_SESSION_EXISTS);
        }
        var activation = activations.lockCurrent(GameMode.CHALLENGE)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var rules = activation.getRuleSet();
        if (rules == null) throw new AppException(ErrorCode.GAME_RULE_UNAVAILABLE);
        boolean timed = resolveTiming(timerEnabled, rules);
        if (timed ? !rules.isTimedAllowed() : !rules.isUntimedAllowed()) {
            throw new AppException(ErrorCode.GAME_TIMER_NOT_SUPPORTED);
        }
        var selected = selection.select(rules.getId());
        var current = questions.lockCurrentActiveCandidates(selected.stream().map(QuestionSelectionCandidate::questionId).toList());
        if (selected.size() != current.size() || !new HashSet<>(selected).equals(new HashSet<>(current))) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        var now = clock.instant();
        if (!family.isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        var game = new GameSession(player, rules, timed, requestId, selected, now);
        games.insert(game);
        games.flush();
        return game;
    }

    private boolean resolveTiming(Boolean requested, GameRuleSet rules) {
        return requested == null ? rules.isDefaultTimerEnabled() : requested;
    }
}
