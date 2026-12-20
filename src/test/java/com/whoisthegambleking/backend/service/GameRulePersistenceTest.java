package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleLevel;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameRuleTier;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GameRulePersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameRuleRepository rules;
    @Autowired private GameRuleVersionService versions;

    private GameRuleRequest definition() {
        return new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30), new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(1, 60)),
                List.of(new GameRuleRequest.Level(10L, true), new GameRuleRequest.Level(Long.MAX_VALUE, false)),
                10, 86400, true, true, true);
    }

    private UUID insert() {
        return versions.create(definition());
    }

    @Test
    void roundTripPreservesOrderedQuotasScoresTimingAndUuidVersionAndCallerRollbackRemovesWholeAggregate() {
        var id = insert();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var loaded = rules.findById(id).orElseThrow();
            assertThat(id.version()).isEqualTo(7);
            assertThat(loaded.getCreatedAt()).isEqualTo(NOW);
            assertThat(loaded.getQuestionCount()).isEqualTo(2);
            assertThat(loaded.getMaxPerSubcategory()).isEqualTo(2);
            assertThat(loaded.getPresentationSeconds()).isEqualTo(10);
            assertThat(loaded.getInactivitySeconds()).isEqualTo(86400);
            assertThat(loaded.isTimedAllowed()).isTrue();
            assertThat(loaded.isUntimedAllowed()).isTrue();
            assertThat(loaded.isDefaultTimerEnabled()).isTrue();
            assertThat(loaded.getTiers()).extracting(GameRuleTier::getTier).containsExactly(1, 2, 3);
            assertThat(loaded.getTiers()).extracting(GameRuleTier::getQuestionCount).containsExactly(1, 0, 1);
            assertThat(loaded.getTiers()).extracting(GameRuleTier::getAnswerSeconds).containsExactly(30, 45, 60);
            assertThat(loaded.getLevels()).extracting(GameRuleLevel::getQuestionNumber).containsExactly(1, 2);
            assertThat(loaded.getLevels()).extracting(GameRuleLevel::getScore).containsExactly(10L, Long.MAX_VALUE);
            assertThat(loaded.getLevels()).extracting(GameRuleLevel::isGuaranteed).containsExactly(true, false);
            assertThat(loaded.getTiers()).allSatisfy(t -> assertThat(t.getId().version()).isEqualTo(7));
            assertThat(loaded.getLevels()).allSatisfy(l -> assertThat(l.getId().version()).isEqualTo(7));
        });
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            versions.create(definition()); entities.flush(); tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"count", "presentation", "inactivity", "timing", "default", "missing-created",
            "tier-number", "tier-quota", "tier-time", "duplicate-tier", "level-number", "score",
            "missing-guarantee", "subcategory-cap", "duplicate-level", "missing-parent", "delete-parent"})
    void realSqlConstraintsRejectInvalidWritesAndPreserveEveryTable(String scenario) {
        UUID id = insert(); var before = snapshot();
        assertThatThrownBy(() -> {
            switch (scenario) {
                case "subcategory-cap" -> jdbc.update("UPDATE game_rule_sets SET max_per_subcategory=101 WHERE id=?", id);
                case "count" -> jdbc.update("UPDATE game_rule_sets SET question_count=101 WHERE id=?", id);
                case "presentation" -> jdbc.update("UPDATE game_rule_sets SET presentation_seconds=0 WHERE id=?", id);
                case "inactivity" -> jdbc.update("UPDATE game_rule_sets SET inactivity_seconds=604801 WHERE id=?", id);
                case "timing" -> jdbc.update("UPDATE game_rule_sets SET timed_allowed=FALSE,untimed_allowed=FALSE WHERE id=?", id);
                case "default" -> jdbc.update("UPDATE game_rule_sets SET timed_allowed=FALSE WHERE id=?", id);
                case "missing-created" -> jdbc.update("UPDATE game_rule_sets SET created_at=NULL WHERE id=?", id);
                case "tier-number" -> jdbc.update("UPDATE game_rule_tiers SET tier=4 WHERE rule_set_id=? AND tier=1", id);
                case "tier-quota" -> jdbc.update("UPDATE game_rule_tiers SET question_count=-1 WHERE rule_set_id=? AND tier=1", id);
                case "tier-time" -> jdbc.update("UPDATE game_rule_tiers SET answer_seconds=0 WHERE rule_set_id=? AND tier=1", id);
                case "duplicate-tier" -> jdbc.update("UPDATE game_rule_tiers SET tier=1 WHERE rule_set_id=? AND tier=2", id);
                case "level-number" -> jdbc.update("UPDATE game_rule_levels SET question_number=0 WHERE rule_set_id=?", id);
                case "score" -> jdbc.update("UPDATE game_rule_levels SET score=0 WHERE rule_set_id=?", id);
                case "missing-guarantee" -> jdbc.update("UPDATE game_rule_levels SET guaranteed=NULL WHERE rule_set_id=?", id);
                case "duplicate-level" -> jdbc.update("UPDATE game_rule_levels SET question_number=1 WHERE rule_set_id=? AND question_number=2", id);
                case "missing-parent" -> jdbc.update("UPDATE game_rule_levels SET rule_set_id=? WHERE rule_set_id=?", UUID.fromString("00000000-0000-0000-0000-000000000001"), id);
                case "delete-parent" -> jdbc.update("DELETE FROM game_rule_sets WHERE id=?", id);
                default -> throw new AssertionError(scenario);
            }
        }).isInstanceOf(DataAccessException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void invalidChildWriteRollsBackParentAndAllAlreadyInsertedRows() {
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var version = new GameRuleSet(definition(), NOW); rules.insert(version); entities.flush();
            jdbc.update("UPDATE game_rule_levels SET score=-1 WHERE rule_set_id=?", version.getId());
        })).isInstanceOf(DataAccessException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"quota-total", "increasing-scores"})
    void serviceRejectsCrossRowInconsistencyBeforeAnyVersionIsPersisted(String scenario) {
        insert(); var before = snapshot(); var input = definition();
        var invalid = scenario.equals("quota-total")
                ? new GameRuleRequest(input.tiers(), List.of(input.levels().getFirst()), 10, 86400, true, true, true)
                : new GameRuleRequest(input.tiers(), List.of(input.levels().getFirst(), new GameRuleRequest.Level(10L, false)),
                        10, 86400, true, true, true);
        assertThatThrownBy(() -> versions.create(invalid)).isInstanceOfSatisfying(AppException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
            assertThat(error.getDetails()).singleElement().satisfies(detail ->
                    assertThat(detail.field()).isEqualTo(scenario.equals("quota-total") ? "tiers" : "levels[1].score"));
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void managedVersionAndChildrenCannotOverwriteStoredRulesAndCollectionsRejectMutation() {
        UUID id = insert(); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var version = rules.findById(id).orElseThrow();
            var tier = version.getTiers().getFirst(); var level = version.getLevels().getFirst();
            assertThatThrownBy(() -> version.getTiers().clear()).isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> version.getLevels().clear()).isInstanceOf(UnsupportedOperationException.class);
            // Simulate an accidental internal edit despite the absence of entity setters.
            ReflectionTestUtils.setField(version, "presentationSeconds", 20);
            ReflectionTestUtils.setField(version, "maxPerSubcategory", 1);
            ReflectionTestUtils.setField(tier, "answerSeconds", 120);
            ReflectionTestUtils.setField(level, "score", 500L);
            entities.flush(); entities.clear();
            var reloaded = rules.findById(id).orElseThrow();
            assertThat(reloaded.getPresentationSeconds()).isEqualTo(10);
            assertThat(reloaded.getMaxPerSubcategory()).isEqualTo(2);
            assertThat(reloaded.getTiers().getFirst().getAnswerSeconds()).isEqualTo(30);
            assertThat(reloaded.getLevels().getFirst().getScore()).isEqualTo(10L);
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void changedDefinitionCreatesIndependentVersionAndPreservesEarlierRules() {
        var original = definition();
        var tiers = new ArrayList<>(original.tiers()); var levels = new ArrayList<>(original.levels());
        var request = new GameRuleRequest(tiers, levels, 10, 86400, true, true, true);
        UUID oldId = versions.create(request); var before = snapshot();
        tiers.set(0, new GameRuleRequest.Tier(2, 90)); tiers.set(2, new GameRuleRequest.Tier(0, 60));
        levels.set(0, new GameRuleRequest.Level(20L, false));
        UUID newId = versions.create(request);
        assertThat(newId).isNotEqualTo(oldId);
        assertThat(newId.version()).isEqualTo(7);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var oldVersion = rules.findById(oldId).orElseThrow();
            var newVersion = rules.findById(newId).orElseThrow();
            assertThat(oldVersion.getTiers().getFirst().getQuestionCount()).isEqualTo(1);
            assertThat(oldVersion.getTiers().getFirst().getAnswerSeconds()).isEqualTo(30);
            assertThat(oldVersion.getLevels().getFirst().getScore()).isEqualTo(10L);
            assertThat(oldVersion.getLevels().getFirst().isGuaranteed()).isTrue();
            assertThat(newVersion.getTiers().getFirst().getQuestionCount()).isEqualTo(2);
            assertThat(newVersion.getTiers().getFirst().getAnswerSeconds()).isEqualTo(90);
            assertThat(newVersion.getLevels().getFirst().getScore()).isEqualTo(20L);
            assertThat(newVersion.getLevels().getFirst().isGuaranteed()).isFalse();
            assertThat(newVersion.getCreatedAt()).isEqualTo(NOW);
        });
        var after = snapshot();
        for (String table : before.keySet()) {
            if (table.startsWith("GAME_RULE_")) assertThat(after.get(table)).containsAll(before.get(table));
            else assertThat(after.get(table)).isEqualTo(before.get(table));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_rule_sets", Integer.class)).isEqualTo(2);
    }
}
