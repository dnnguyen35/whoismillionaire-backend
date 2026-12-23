package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.ExpertPanelResponse;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameExpertPanelUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.ExpertPanelMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameExpertPanelUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Owned first use and immutable replay. HTTP/current metadata and playback are separate checkpoints. */
@Service
public class ExpertPanelService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GameExpertPanelUseRepository uses;
    private final GameFiftyFiftyUseRepository fifties;
    private final AdvisorRepository advisors;
    private final AdvisorResponseRepository responses;
    private final ExpertPanelSelectionService selection;
    private final ExpertPanelOptionService options;
    private final ExpertPanelMapper mapper;
    private final GameReconciliationService reconciliation;
    private final Clock clock;

    public ExpertPanelService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GameExpertPanelUseRepository uses, GameFiftyFiftyUseRepository fifties, AdvisorRepository advisors,
            AdvisorResponseRepository responses, ExpertPanelSelectionService selection, ExpertPanelOptionService options,
            ExpertPanelMapper mapper, GameReconciliationService reconciliation, Clock clock) {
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
        this.options = options;
        this.mapper = mapper;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    @Transactional
    public ExpertPanelResponse use(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number) {
        if (sessionId == null || requestId == null || number < 1 || number > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(sessionId, requestId);
        if (previous.isPresent()) {
            var receipt = previous.get();
            if (receipt.getAction() != GamePresentationAction.ASK_EXPERTS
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
        if (FixedChallengeRuleService.SYSTEM_KEY.equals(game.getRuleSet().getSystemKey())
                && number < FixedChallengeRuleService.EXPERT_PANEL_UNLOCK_QUESTION) {
            throw new AppException(ErrorCode.GAME_LIFELINE_LOCKED);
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
        var suggested = options.selectSuggestedOptions(selection.selectCorrectAnswers(question.tier()), key.correctOption(), eliminated);
        var panel = selectPanel(key.questionVersionId(), suggested, owned.now());
        // Lock every advisor before any response, with a stable order across overlapping panels/admin review.
        Map<UUID, Advisor> lockedAdvisors = new LinkedHashMap<>();
        panel.stream().map(r -> r.getAdvisor().getId()).sorted().forEach(id ->
                lockedAdvisors.put(id, advisors.lockCurrent(id).orElseThrow(this::unavailable)));
        Map<UUID, AdvisorResponse> lockedResponses = new LinkedHashMap<>();
        panel.stream().map(AdvisorResponse::getId).sorted().forEach(id ->
                lockedResponses.put(id, responses.lockCurrent(id).orElseThrow(this::unavailable)));
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        requireWindow(owned, now);
        for (int position = 0; position < 3; position++) {
            var candidate = panel.get(position);
            var advisor = lockedAdvisors.get(candidate.getAdvisor().getId());
            var response = lockedResponses.get(candidate.getId());
            if (!advisor.isEnabled() || response.getStatus() != AdvisorResponseStatus.APPROVED
                    || !response.getAdvisor().getId().equals(advisor.getId())
                    || !response.getQuestionVersion().getId().equals(key.questionVersionId())
                    || response.getRole() != AdvisorResponseRole.ASK_EXPERTS
                    || !response.getSuggestedOption().equals(suggested.get(position))
                    || response.getApprovedAt() == null || now.isBefore(response.getApprovedAt())
                    || now.isBefore(response.getUpdatedAt()) || now.isBefore(advisor.getUpdatedAt())) {
                throw unavailable();
            }
        }
        var accepted = panel.stream().map(r -> lockedResponses.get(r.getId())).toList();
        var use = new GameExpertPanelUse(game, key.questionVersionId(), accepted, now);
        game.extendExpertPanelDeadline();
        uses.insert(use);
        games.flush();
        var receipt = GamePresentationCommand.expertPanel(game, requestId, use);
        commands.insert(receipt);
        games.flush();
        return mapper.toResponse(use, accepted, receipt);
    }

    /** Caller already authorized and holds the session lock. Does not reconcile or extend. */
    ExpertPanelResponse currentLocked(GameSession game, Instant now) {
        var saved = uses.findBySessionIdAndPlayerId(game.getId(), game.getPlayer().getId()).orElse(null);
        if (saved == null) return null;
        var receipt = commands.findExpertPanelBySessionId(game.getId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        return originalLocked(game, saved, receipt, now);
    }

    private ExpertPanelResponse originalLocked(GameSession game, GameExpertPanelUse saved,
            GamePresentationCommand receipt, Instant now) {
        if (receipt.getAction() != GamePresentationAction.ASK_EXPERTS
                || !game.getId().equals(saved.getSessionId()) || !game.getId().equals(receipt.getSessionId())
                || !Integer.valueOf(saved.getQuestionNumber()).equals(receipt.getQuestionNumber())
                || !saved.getId().equals(receipt.getExpertPanelId())
                || saved.isTimerEnabled() != game.isTimerEnabled()
                || !Boolean.valueOf(saved.isTimerEnabled()).equals(receipt.getTimerEnabled())
                || !saved.getUsedAt().equals(receipt.getRecordedAt()) || now.isBefore(saved.getUsedAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var responseIds = List.of(saved.getResponseOneId(), saved.getResponseTwoId(), saved.getResponseThreeId());
        var advisorIds = List.of(saved.getAdvisorOneId(), saved.getAdvisorTwoId(), saved.getAdvisorThreeId());
        var labels = List.of(saved.getSuggestedOptionOne(), saved.getSuggestedOptionTwo(), saved.getSuggestedOptionThree());
        var panel = responseIds.stream().map(id -> responses.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR))).toList();
        for (int position = 0; position < 3; position++) {
            var response = panel.get(position);
            if (!response.getAdvisor().getId().equals(advisorIds.get(position))
                    || !response.getQuestionVersion().getId().equals(saved.getQuestionVersionId())
                    || response.getRole() != AdvisorResponseRole.ASK_EXPERTS
                    || !response.getSuggestedOption().equals(labels.get(position))) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
        }
        // Text and bindings are immutable; later review/disable cannot rewrite original receipts.
        return mapper.toResponse(saved, panel, receipt);
    }

    private List<AdvisorResponse> selectPanel(UUID versionId, List<String> suggested, Instant now) {
        Map<String, List<AdvisorResponse>> candidates = new LinkedHashMap<>();
        for (String option : suggested) {
            candidates.computeIfAbsent(option, label -> responses.findExpertPanelCandidates(versionId, label, now));
        }
        // Exactly three positions: a bounded search (at most 27 assignments) avoids a greedy dead end.
        for (var first : candidates.get(suggested.get(0))) {
            for (var second : candidates.get(suggested.get(1))) {
                if (first.getAdvisor().getId().equals(second.getAdvisor().getId())) continue;
                for (var third : candidates.get(suggested.get(2))) {
                    if (!third.getAdvisor().getId().equals(first.getAdvisor().getId())
                            && !third.getAdvisor().getId().equals(second.getAdvisor().getId())) {
                        return List.of(first, second, third);
                    }
                }
            }
        }
        throw unavailable();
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
