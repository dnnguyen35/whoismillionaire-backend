package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.util.UUID;

/** Original successful command outcome; never updated with later game state. */
@Entity
@Immutable
@Table(name = "game_presentation_commands")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GamePresentationCommand {
    @Id private UUID id;
    @Column(name = "session_id", nullable = false, updatable = false) private UUID sessionId;
    @Column(name = "request_id", nullable = false, updatable = false) private UUID requestId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false) private GamePresentationAction action;
    @Column(name = "question_number", updatable = false) private Integer questionNumber;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false) private GameSessionPhase phase;
    @Column(name = "presented_at", updatable = false) private Instant presentedAt;
    @Column(name = "presentation_expires_at", updatable = false) private Instant presentationExpiresAt;
    @Column(name = "answer_started_at", updatable = false) private Instant answerStartedAt;
    @Column(name = "expires_at", updatable = false) private Instant expiresAt;
    @Column(name = "recorded_at", nullable = false, updatable = false) private Instant recordedAt;
    @Column(name = "selected_option", length = 1, updatable = false) private String selectedOption;
    @Column(name = "answer_id", updatable = false) private UUID answerId;
    @Column(name = "fifty_fifty_id", updatable = false) private UUID fiftyFiftyId;
    @Column(name = "audience_id", updatable = false) private UUID audienceId;
    @Column(name = "phone_friend_id", updatable = false) private UUID phoneFriendId;
    @Column(name = "expert_panel_id", updatable = false) private UUID expertPanelId;
    @Enumerated(EnumType.STRING)
    @Column(name = "exit_from_phase", length = 24, updatable = false) private GameSessionPhase exitFromPhase;
    @Column(name = "timer_enabled", updatable = false) private Boolean timerEnabled;
    @Column(updatable = false) private Long score;
    @Column(name = "guaranteed_score", updatable = false) private Long guaranteedScore;
    @Column(name = "last_answered_at", updatable = false) private Instant lastAnsweredAt;
    @Column(name = "inactivity_expires_at", updatable = false) private Instant inactivityExpiresAt;
    @Enumerated(EnumType.STRING)
    @Column(length = 16, updatable = false) private GameSessionResult result;
    @Column(name = "finished_at", updatable = false) private Instant finishedAt;

    // Caller authorizes and validates the command and supplies a microsecond Clock instant.
    public GamePresentationCommand(GameSession game, UUID requestId, GamePresentationAction action, Instant now) {
        id = UuidCreator.getTimeOrderedEpoch(now);
        sessionId = game.getId();
        this.requestId = requestId;
        this.action = action;
        questionNumber = game.getCurrentQuestionNumber();
        phase = game.getPhase();
        presentedAt = game.getPresentedAt();
        presentationExpiresAt = game.getPresentationExpiresAt();
        answerStartedAt = game.getAnswerStartedAt();
        expiresAt = game.getExpiresAt();
        recordedAt = now;
    }

    // Capture before replacing the session's current-question window; never reconstruct replay from later state.
    public GamePresentationCommand(GameSession game, UUID requestId, GameAnswer answer) {
        this(game, requestId, GamePresentationAction.SUBMIT_ANSWER, answer.getAnsweredAt());
        if (!game.getId().equals(answer.getSessionId())
                || !Integer.valueOf(answer.getQuestionNumber()).equals(game.getCurrentQuestionNumber())) {
            throw new IllegalArgumentException("Answer must belong to the current session question");
        }
        selectedOption = answer.getSelectedOption();
        answerId = answer.getId();
        phase = answer.getPhase();
        answerStartedAt = answer.getAnswerStartedAt();
        expiresAt = answer.getExpiresAt();
    }

    // Save the original active window in the same request namespace as all other game commands.
    public static GamePresentationCommand fiftyFifty(GameSession game, UUID requestId, GameFiftyFiftyUse use) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null
                || !game.getId().equals(use.getSessionId())
                || !Integer.valueOf(use.getQuestionNumber()).equals(game.getCurrentQuestionNumber())
                || game.isTimerEnabled() != use.isTimerEnabled()) {
            throw new IllegalArgumentException("50:50 receipt must describe this active session question");
        }
        var command = new GamePresentationCommand(game, requestId, GamePresentationAction.FIFTY_FIFTY, use.getUsedAt());
        command.fiftyFiftyId = use.getId();
        command.timerEnabled = use.isTimerEnabled();
        return command;
    }

    // Bind the original poll to the same request namespace and active window as all other game commands.
    public static GamePresentationCommand audience(GameSession game, UUID requestId, GameAudienceUse use) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null
                || !game.getId().equals(use.getSessionId())
                || !Integer.valueOf(use.getQuestionNumber()).equals(game.getCurrentQuestionNumber())
                || game.isTimerEnabled() != use.isTimerEnabled()) {
            throw new IllegalArgumentException("Audience receipt must describe this active session question");
        }
        var command = new GamePresentationCommand(game, requestId, GamePresentationAction.ASK_AUDIENCE, use.getUsedAt());
        command.audienceId = use.getId();
        command.timerEnabled = use.isTimerEnabled();
        return command;
    }

    // Capture the accepted suggestion and its active window in the shared request namespace.
    public static GamePresentationCommand phoneFriend(GameSession game, UUID requestId, GamePhoneFriendUse use) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null
                || !game.getId().equals(use.getSessionId())
                || !Integer.valueOf(use.getQuestionNumber()).equals(game.getCurrentQuestionNumber())
                || game.isTimerEnabled() != use.isTimerEnabled()) {
            throw new IllegalArgumentException("Phone receipt must describe this active session question");
        }
        var command = new GamePresentationCommand(game, requestId, GamePresentationAction.PHONE_A_FRIEND, use.getUsedAt());
        command.phoneFriendId = use.getId();
        command.timerEnabled = use.isTimerEnabled();
        return command;
    }

    // Capture the accepted panel and its active window in the shared request namespace.
    public static GamePresentationCommand expertPanel(GameSession game, UUID requestId, GameExpertPanelUse use) {
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE || game.getActivePlayerId() == null
                || !game.getId().equals(use.getSessionId())
                || !Integer.valueOf(use.getQuestionNumber()).equals(game.getCurrentQuestionNumber())
                || game.isTimerEnabled() != use.isTimerEnabled()) {
            throw new IllegalArgumentException("Expert receipt must describe this active session question");
        }
        var command = new GamePresentationCommand(game, requestId, GamePresentationAction.ASK_EXPERTS, use.getUsedAt());
        command.expertPanelId = use.getId();
        command.timerEnabled = use.isTimerEnabled();
        return command;
    }

    // Capture the finished root plus its prior phase; replay never reconstructs this snapshot from later state.
    public static GamePresentationCommand exit(GameSession game, UUID requestId, GameSessionPhase fromPhase) {
        if (game.getPhase() != GameSessionPhase.FINISHED || game.getActivePlayerId() != null
                || (game.getResult() != GameSessionResult.STOPPED && game.getResult() != GameSessionResult.ABANDONED)
                || fromPhase == null || fromPhase == GameSessionPhase.FINISHED
                || (game.getResult() == GameSessionResult.STOPPED && fromPhase != GameSessionPhase.BETWEEN_QUESTIONS)) {
            throw new IllegalArgumentException("Exit receipt must describe a completed voluntary exit and its prior phase");
        }
        var action = game.getResult() == GameSessionResult.STOPPED ? GamePresentationAction.STOP : GamePresentationAction.ABANDON;
        var command = new GamePresentationCommand(game, requestId, action, game.getFinishedAt());
        command.exitFromPhase = fromPhase;
        command.timerEnabled = game.isTimerEnabled();
        command.score = game.getScore();
        command.guaranteedScore = game.getGuaranteedScore();
        command.lastAnsweredAt = game.getLastAnsweredAt();
        command.inactivityExpiresAt = game.getInactivityExpiresAt();
        command.result = game.getResult();
        command.finishedAt = game.getFinishedAt();
        return command;
    }
}
