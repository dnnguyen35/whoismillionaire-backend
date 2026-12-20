package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Nontrivial aggregate invariants: rejected updates must never partially reset the clock state. */
class GameSessionTimingInvariantTest {
    private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");

    private GameSession game(boolean timed) {
        var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, 86400, true, true, true), NOW);
        return new GameSession(new Player("Player", AvatarCode.AVATAR_01, NOW), rules, timed, new UUID(0, 1),
                List.of(new QuestionSelectionCandidate(1, new UUID(0, 2), 1, 1, 1, "first"),
                        new QuestionSelectionCandidate(2, new UUID(0, 3), 1, 2, 1, "second")), NOW);
    }

    private List<Object> state(GameSession game) {
        return Arrays.asList(game.getPhase(), game.getCurrentQuestionNumber(), game.getPresentedAt(),
                game.getPresentationExpiresAt(), game.getAnswerStartedAt(), game.getExpiresAt());
    }

    @ParameterizedTest @ValueSource(strings = {"question-zero", "question-too-large", "before-creation", "empty-window", "reopen", "released"})
    void invalidPresentationCannotChangeAnyRuntimeField(String scenario) {
        var game = game(true);
        if (scenario.equals("reopen")) game.present(1, NOW, NOW.plusSeconds(10));
        if (scenario.equals("released")) ReflectionTestUtils.setField(game, "activePlayerId", null);
        var before = state(game);
        int number = scenario.equals("question-zero") ? 0 : scenario.equals("question-too-large") ? 3 : 1;
        Instant start = scenario.equals("before-creation") ? NOW.minusSeconds(1) : NOW;
        Instant deadline = scenario.equals("empty-window") ? start : start.plusSeconds(10);
        assertThatThrownBy(() -> game.present(number, start, deadline))
                .isInstanceOf(scenario.equals("reopen") || scenario.equals("released") ? IllegalStateException.class : IllegalArgumentException.class);
        assertThat(state(game)).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"no-presentation", "restart", "before-presented", "after-presentation",
            "missing-deadline", "nonpositive-deadline", "unexpected-untimed"})
    void invalidActivationCannotResetOrPartiallyChangeAnyRuntimeField(String scenario) {
        var game = game(!scenario.equals("unexpected-untimed"));
        if (!scenario.equals("no-presentation")) game.present(1, NOW, NOW.plusSeconds(10));
        if (scenario.equals("restart")) game.startAnswering(NOW.plusSeconds(1), NOW.plusSeconds(31));
        var before = state(game);
        Instant start = switch (scenario) {
            case "before-presented" -> NOW.minusSeconds(1);
            case "after-presentation" -> NOW.plusSeconds(11);
            default -> NOW.plusSeconds(2);
        };
        Instant deadline = switch (scenario) {
            case "missing-deadline" -> null;
            case "nonpositive-deadline" -> start;
            default -> start.plusSeconds(30);
        };
        assertThatThrownBy(() -> game.startAnswering(start, deadline))
                .isInstanceOf(scenario.equals("no-presentation") || scenario.equals("restart") ? IllegalStateException.class : IllegalArgumentException.class);
        assertThat(state(game)).isEqualTo(before);
    }
}
