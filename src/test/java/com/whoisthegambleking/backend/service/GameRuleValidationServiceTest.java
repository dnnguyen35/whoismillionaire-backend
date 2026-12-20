package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest.Level;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest.Tier;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class GameRuleValidationServiceTest {
    private final GameRuleValidationService validator = new GameRuleValidationService();

    @Test
    void acceptsClassicFifteenQuestionConfigurationWithFiveAndTenGuarantees() {
        var levels = IntStream.rangeClosed(1, 15)
                .mapToObj(number -> new Level(number * 100L, number == 5 || number == 10)).toList();
        var rules = rules(List.of(new Tier(5, 30), new Tier(5, 45), new Tier(5, 60)), levels);
        assertThatCode(() -> validator.validate(rules)).doesNotThrowAnyException();
        assertThat(rules.levels()).filteredOn(Level::guaranteed).extracting(Level::score).containsExactly(500L, 1000L);
    }

    @Test
    void allowsAdminDefinedQuestionCountTierQuotasGuaranteesAndUntimedDefault() {
        var levels = List.of(new Level(10L, false), new Level(25L, true), new Level(100L, false), new Level(1000L, false));
        var rules = new GameRuleRequest(List.of(new Tier(1, 20), new Tier(2, 40), new Tier(1, 90)),
                levels, 15, 3600, false, true, false);
        assertThatCode(() -> validator.validate(rules)).doesNotThrowAnyException();
        assertThat(rules.levels()).hasSize(4);
        assertThat(rules.levels().getLast().score()).isEqualTo(1000L);
    }

    @Test
    void acceptsBoundedMaximumCountZeroTierQuotasAndFullBigintScoresWithoutSumming() {
        var levels = new ArrayList<>(IntStream.rangeClosed(1, 99).mapToObj(n -> new Level((long) n, false)).toList());
        levels.add(new Level(Long.MAX_VALUE, false));
        var rules = new GameRuleRequest(List.of(new Tier(100, 3600), new Tier(0, 1), new Tier(0, 1)),
                levels, 300, 604800, true, false, true);
        assertThatCode(() -> validator.validate(rules)).doesNotThrowAnyException();
    }

    @Test
    void acceptsSingleQuestionAndBothTimingOptionsWithUntimedDefault() {
        var rules = new GameRuleRequest(List.of(new Tier(1, 1), new Tier(0, 30), new Tier(0, 60)),
                List.of(new Level(1L, true)), 1, 1, true, true, false);
        assertThatCode(() -> validator.validate(rules)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRules")
    void rejectsInconsistentRulesWithStableCodeStatusAndFieldDetails(String scenario, GameRuleRequest rules, String field) {
        var error = catchThrowableOfType(AppException.class, () -> validator.validate(rules));
        assertThat(error).isNotNull();
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(error.getDetails()).singleElement().satisfies(detail -> {
            assertThat(detail.field()).isEqualTo(field);
            assertThat(detail.message()).isNotBlank();
        });
    }

    private static Stream<Arguments> invalidRules() {
        var tiers = List.of(new Tier(1, 30), new Tier(1, 45), new Tier(1, 60));
        var levels = List.of(new Level(10L, false), new Level(20L, true), new Level(30L, false));
        return Stream.of(
                Arguments.of("missing rules", null, "rules"),
                Arguments.of("missing levels", rules(tiers, null), "levels"),
                Arguments.of("empty ladder", rules(tiers, List.of()), "levels"),
                Arguments.of("oversized ladder", rules(tiers, IntStream.rangeClosed(1, 101)
                        .mapToObj(n -> new Level((long) n, false)).toList()), "levels"),
                Arguments.of("missing catalog tier", rules(tiers.subList(0, 2), levels), "tiers"),
                Arguments.of("null tier", rules(Arrays.asList(null, tiers.get(1), tiers.get(2)), levels), "tiers[0]"),
                Arguments.of("negative quota", rules(List.of(new Tier(-1, 30), tiers.get(1), tiers.get(2)), levels), "tiers[0].questionCount"),
                Arguments.of("missing quota", rules(List.of(new Tier(null, 30), tiers.get(1), tiers.get(2)), levels), "tiers[0].questionCount"),
                Arguments.of("unbounded answer timer", rules(List.of(new Tier(1, 3601), tiers.get(1), tiers.get(2)), levels), "tiers[0].answerSeconds"),
                Arguments.of("quota total mismatch", rules(List.of(new Tier(2, 30), tiers.get(1), tiers.get(2)), levels), "tiers"),
                Arguments.of("null level", rules(tiers, Arrays.asList(null, levels.get(1), levels.get(2))), "levels[0]"),
                Arguments.of("missing score", rules(tiers, List.of(new Level(null, false), levels.get(1), levels.get(2))), "levels[0].score"),
                Arguments.of("nonpositive total", rules(tiers, List.of(new Level(0L, false), levels.get(1), levels.get(2))), "levels[0].score"),
                Arguments.of("repeated total", rules(tiers, List.of(levels.get(0), new Level(10L, true), levels.get(2))), "levels[1].score"),
                Arguments.of("missing guarantee flag", rules(tiers, List.of(new Level(10L, null), levels.get(1), levels.get(2))), "levels[0].guaranteed"),
                Arguments.of("zero subcategory cap", new GameRuleRequest(tiers, levels, 10, 86400, true, true, true, 0), "maxPerSubcategory"),
                Arguments.of("unbounded subcategory cap", new GameRuleRequest(tiers, levels, 10, 86400, true, true, true, 101), "maxPerSubcategory"),
                Arguments.of("zero presentation", new GameRuleRequest(tiers, levels, 0, 86400, true, true, true), "presentationSeconds"),
                Arguments.of("unbounded inactivity", new GameRuleRequest(tiers, levels, 10, 604801, true, true, true), "inactivitySeconds"),
                Arguments.of("missing timing flag", new GameRuleRequest(tiers, levels, 10, 86400, null, true, true), "timing"),
                Arguments.of("no supported timing", new GameRuleRequest(tiers, levels, 10, 86400, false, false, true), "timing"),
                Arguments.of("unsupported timed default", new GameRuleRequest(tiers, levels, 10, 86400, false, true, true), "defaultTimerEnabled"),
                Arguments.of("unsupported untimed default", new GameRuleRequest(tiers, levels, 10, 86400, true, false, false), "defaultTimerEnabled")
        );
    }

    private static GameRuleRequest rules(List<Tier> tiers, List<Level> levels) {
        return new GameRuleRequest(tiers, levels, 10, 86400, true, true, true);
    }
}
