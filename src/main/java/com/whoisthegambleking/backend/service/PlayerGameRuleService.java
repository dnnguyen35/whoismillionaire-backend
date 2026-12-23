package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.GameLifelineAvailabilityResponse;
import com.whoisthegambleking.backend.dto.response.PlayerGameRulesResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameLifeline;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerGameRuleMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GameExpertPanelUseRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePhoneFriendUseRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PlayerGameRuleService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameRuleActivationRepository activations;
    private final GameRuleRepository rules;
    private final GameSessionRepository games;
    private final GameFiftyFiftyUseRepository fiftyFifty;
    private final GameAudienceUseRepository audience;
    private final GamePhoneFriendUseRepository phone;
    private final GameExpertPanelUseRepository experts;
    private final GameReconciliationService reconciliation;
    private final PlayerGameRuleMapper mapper;
    private final Clock clock;

    public PlayerGameRuleService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameRuleActivationRepository activations, GameRuleRepository rules,
            GameSessionRepository games, GameFiftyFiftyUseRepository fiftyFifty, GameAudienceUseRepository audience,
            GamePhoneFriendUseRepository phone, GameExpertPanelUseRepository experts,
            GameReconciliationService reconciliation, PlayerGameRuleMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.activations = activations;
        this.rules = rules;
        this.games = games;
        this.fiftyFifty = fiftyFifty;
        this.audience = audience;
        this.phone = phone;
        this.experts = experts;
        this.reconciliation = reconciliation;
        this.mapper = mapper;
        this.clock = clock;
    }

    public PlayerGameRulesResponse current(PlayerPrincipal principal) {
        authorize(principal);
        UUID id = activations.findCurrentRuleSetId(GameMode.CHALLENGE)
                .orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_UNAVAILABLE));
        return describe(rules.findById(id).orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_NOT_FOUND)));
    }

    public PlayerGameRulesResponse saved(PlayerPrincipal principal, UUID sessionId) {
        return describe(owned(principal, sessionId).game().getRuleSet());
    }

    public GameLifelineAvailabilityResponse lifelines(PlayerPrincipal principal, UUID sessionId) {
        var owned = owned(principal, sessionId);
        var game = owned.game();
        reconciliation.reconcileLocked(game, owned.now());
        games.flush();
        UUID playerId = game.getPlayer().getId();
        var states = List.of(
                state(game, GameLifeline.FIFTY_FIFTY, fiftyFifty.findBySessionIdAndPlayerId(sessionId, playerId).isPresent()),
                state(game, GameLifeline.ASK_AUDIENCE, audience.findBySessionIdAndPlayerId(sessionId, playerId).isPresent()),
                state(game, GameLifeline.PHONE_A_FRIEND, phone.findBySessionIdAndPlayerId(sessionId, playerId).isPresent()),
                state(game, GameLifeline.ASK_EXPERTS, experts.findBySessionIdAndPlayerId(sessionId, playerId).isPresent()));
        return mapper.toAvailability(game, owned.now(), states);
    }

    private PlayerGameRulesResponse describe(GameRuleSet rule) {
        var definitions = List.of(
                mapper.toLifelineRule(GameLifeline.FIFTY_FIFTY, 1, 0, 0),
                mapper.toLifelineRule(GameLifeline.ASK_AUDIENCE, 1, 0, 0),
                mapper.toLifelineRule(GameLifeline.PHONE_A_FRIEND, 1, 30, 1),
                mapper.toLifelineRule(GameLifeline.ASK_EXPERTS, expertUnlock(rule), 60, 3));
        return mapper.toRules(rule, mapper.toPayouts(rule), definitions);
    }

    private GameLifelineAvailabilityResponse.LifelineState state(GameSession game, GameLifeline type, boolean used) {
        int unlock = type == GameLifeline.ASK_EXPERTS ? expertUnlock(game.getRuleSet()) : 1;
        // The fixed panel unlocks immediately after the q5 guarantee is reached, including BETWEEN_QUESTIONS.
        boolean unlocked = unlock == 1 || (game.getCurrentQuestionNumber() != null
                && game.getCurrentQuestionNumber() >= unlock)
                || game.getGuaranteedScore() >= game.getRuleSet().getLevels().get(unlock - 2).getScore();
        boolean eligible = unlocked && !used && game.getPhase() == GameSessionPhase.QUESTION_ACTIVE
                && game.getActivePlayerId() != null;
        return mapper.toLifelineState(type, used, unlocked, eligible, unlock);
    }

    private int expertUnlock(GameRuleSet rule) {
        return FixedChallengeRuleService.SYSTEM_KEY.equals(rule.getSystemKey())
                ? FixedChallengeRuleService.EXPERT_PANEL_UNLOCK_QUESTION : 1;
    }

    private AuthorizedPlayer authorize(PlayerPrincipal principal) {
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
        return new AuthorizedPlayer(player, family);
    }

    private OwnedGame owned(PlayerPrincipal principal, UUID sessionId) {
        if (sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var authorized = authorize(principal);
        var game = games.lockCurrentByIdAndPlayerId(sessionId, authorized.player().getId())
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_NOT_FOUND));
        var now = clock.instant();
        if (!authorized.family().isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        return new OwnedGame(game, now.truncatedTo(ChronoUnit.MICROS));
    }

    private record AuthorizedPlayer(Player player, AuthSession family) {}
    private record OwnedGame(GameSession game, Instant now) {}
}
