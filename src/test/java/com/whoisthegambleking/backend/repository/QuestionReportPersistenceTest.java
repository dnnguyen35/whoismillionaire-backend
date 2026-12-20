package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import com.whoisthegambleking.backend.support.QuestionReportFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** Real FK/unique/ORM/rollback and lock-refresh boundaries; no service branch duplication. */
class QuestionReportPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private QuestionReportRepository reports;
    private QuestionReportFixtures fixture;

    @BeforeEach void seed() { fixture = QuestionReportFixtures.seed(jdbc); }
    @AfterEach void cleanup() { if (fixture != null) fixture.remove(jdbc); }

    private QuestionReport report(UUID request) {
        return new QuestionReport(fixture.player(), fixture.game(), 1, fixture.version(),
                fixture.opening(), request, "Wrong wording\nPlease check", QuestionReportFixtures.NOW.plusSeconds(2));
    }

    private UUID save() {
        return new TransactionTemplate(transactions).execute(tx -> {
            var report = report(QuestionReportFixtures.id()); reports.insert(report); reports.flush(); return report.getId();
        });
    }

    @Test void insertReloadOwnQueriesAndEncounterUseFrozenVersionAndUuidClock() {
        var request = QuestionReportFixtures.id();
        UUID id = new TransactionTemplate(transactions).execute(tx -> {
            var encounter = reports.findEncounter(fixture.game(), 1, fixture.player()).orElseThrow();
            assertThat(encounter.commandId()).isEqualTo(fixture.opening());
            assertThat(encounter.questionVersionId()).isEqualTo(fixture.version());
            assertThat(reports.findEncounter(fixture.otherGame(), 1, fixture.otherPlayer())).isEmpty();
            assertThat(reports.findEncounter(fixture.game(), 1, fixture.otherPlayer())).isEmpty();
            assertThat(reports.findEncounter(fixture.game(), 2, fixture.player())).isEmpty();
            var created = report(request); reports.insert(created); reports.flush(); return created.getId();
        });
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(QuestionReportFixtures.NOW.plusSeconds(2).toEpochMilli());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var loaded = reports.findByIdAndPlayerId(id, fixture.player()).orElseThrow();
            assertThat(loaded.getDescription()).isEqualTo("Wrong wording\nPlease check");
            assertThat(loaded.getStatus()).isEqualTo(QuestionReportStatus.OPEN);
            assertThat(loaded.getRevision()).isZero();
            assertThat(loaded.getCreatedAt()).isEqualTo(QuestionReportFixtures.NOW.plusSeconds(2));
            assertThat(loaded.getQuestionVersionId()).isEqualTo(fixture.version());
            assertThat(loaded.getReviewedAt()).isNull(); assertThat(loaded.getReviewNote()).isNull();
            assertThat(reports.findByPlayerIdAndRequestId(fixture.player(), request).orElseThrow().getId()).isEqualTo(id);
            assertThat(reports.findByPlayerIdAndQuestionVersionId(fixture.player(), fixture.version()).orElseThrow().getId()).isEqualTo(id);
            assertThat(reports.findByPlayerIdAndRequestId(fixture.otherPlayer(), request)).isEmpty();
            assertThat(reports.findByIdAndPlayerId(id, fixture.otherPlayer())).isEmpty();
            assertThat(reports.findByIdAndPlayerId(QuestionReportFixtures.id(), fixture.player())).isEmpty();
            assertThat(reports.lockCurrent(QuestionReportFixtures.id())).isEmpty();
        });
    }

    @Test void startAnsweringReceiptAloneDoesNotProveOpening() {
        jdbc.update("DELETE FROM game_presentation_commands WHERE id=?", fixture.opening());
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                assertThat(reports.findEncounter(fixture.game(), 1, fixture.player())).isEmpty());
    }

    @Test void duplicateJpaInsertRollsBackAndCallerRollbackRemovesFlushedReport() {
        UUID id = save();
        var before = jdbc.queryForList("SELECT * FROM question_reports");
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            reports.insert(report(QuestionReportFixtures.id())); reports.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForList("SELECT * FROM question_reports")).isEqualTo(before);
        jdbc.update("DELETE FROM question_reports WHERE id=?", id);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            reports.insert(report(QuestionReportFixtures.id())); reports.flush();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_reports", Integer.class)).isEqualTo(1);
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForList("SELECT * FROM question_reports")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"owner", "version", "number", "start-receipt", "action", "request", "duplicate-version",
            "blank", "long", "negative-revision", "unknown-status", "incomplete-review", "review-before-create",
            "missing-reviewer", "blank-note", "long-note", "reviewer-fk", "number-bound"})
    void databaseRejectsDistinctBrokenReportInvariantsWithoutChangingOriginal(String risk) {
        UUID id = save(); var before = jdbc.queryForList("SELECT * FROM question_reports");
        String assignment = switch (risk) {
            case "owner" -> "player_id='" + fixture.otherPlayer() + "'";
            case "version" -> "question_version_id='" + fixture.replacementVersion() + "'";
            case "number" -> "question_number=2";
            case "number-bound" -> "question_number=101";
            case "start-receipt" -> "encounter_command_id='" + fixture.start() + "'";
            case "action" -> "encounter_action='START_ANSWERING'";
            case "blank" -> "description='   '";
            case "long" -> "description='" + "x".repeat(2001) + "'";
            case "negative-revision" -> "revision=-1";
            case "unknown-status" -> "status='OTHER'";
            case "incomplete-review" -> "status='RESOLVED'";
            case "review-before-create" -> "status='RESOLVED',revision=1,reviewer_player_id='" + fixture.otherPlayer()
                    + "',review_note='Checked',reviewed_at=created_at - INTERVAL '1' SECOND";
            case "missing-reviewer" -> "status='DISMISSED',revision=1,review_note='Checked',reviewed_at=created_at";
            case "blank-note" -> "status='RESOLVED',revision=1,reviewer_player_id='" + fixture.otherPlayer()
                    + "',review_note=' ',reviewed_at=created_at";
            case "reviewer-fk" -> "status='RESOLVED',revision=1,reviewer_player_id='" + QuestionReportFixtures.id()
                    + "',review_note='Checked',reviewed_at=created_at";
            case "long-note" -> "review_note='" + "x".repeat(1001) + "'";
            default -> "";
        };
        assertThatThrownBy(() -> {
            if (risk.equals("request")) {
                // A different valid version/encounter isolates request uniqueness from version uniqueness.
                jdbc.update("UPDATE game_sessions SET player_id=? WHERE id=?", fixture.player(), fixture.otherGame());
                jdbc.update("UPDATE game_session_questions SET question_version_id=? WHERE session_id=?", fixture.replacementVersion(), fixture.otherGame());
                UUID opening = QuestionReportFixtures.id();
                jdbc.update("""
                        INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                            presented_at,presentation_expires_at,recorded_at)
                        VALUES (?,?,?,'OPEN_QUESTION',1,'PRESENTING',?,?,?)
                        """, opening, fixture.otherGame(), QuestionReportFixtures.id(), QuestionReportFixtures.AT,
                        QuestionReportFixtures.AT.plusSeconds(10), QuestionReportFixtures.AT);
                jdbc.update("""
                        INSERT INTO question_reports(id,player_id,session_id,question_number,question_version_id,
                            encounter_command_id,request_id,description,created_at)
                        SELECT ?,player_id,?,question_number,?,?,request_id,description,created_at FROM question_reports WHERE id=?
                        """, QuestionReportFixtures.id(), fixture.otherGame(), fixture.replacementVersion(), opening, id);
            } else if (risk.equals("duplicate-version")) {
                jdbc.update("""
                        INSERT INTO question_reports(id,player_id,session_id,question_number,question_version_id,
                            encounter_command_id,request_id,description,created_at)
                        SELECT ?,player_id,session_id,question_number,question_version_id,encounter_command_id,
                            ?,description,created_at FROM question_reports WHERE id=?
                        """, QuestionReportFixtures.id(), QuestionReportFixtures.id(), id);
            } else jdbc.update("UPDATE question_reports SET " + assignment + " WHERE id=?", id);
        }).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForList("SELECT * FROM question_reports")).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"RESOLVED", "DISMISSED"})
    void ormPersistsReviewAndOptimisticRevisionButCannotRewriteSubmission(String state) {
        UUID id = save();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var report = reports.lockCurrent(id).orElseThrow();
            ReflectionTestUtils.setField(report, "description", "Must not replace original");
            ReflectionTestUtils.setField(report, "questionVersionId", fixture.replacementVersion());
            ReflectionTestUtils.setField(report, "status", QuestionReportStatus.valueOf(state));
            ReflectionTestUtils.setField(report, "reviewedAt", QuestionReportFixtures.NOW.plusSeconds(3));
            ReflectionTestUtils.setField(report, "reviewerPlayerId", fixture.otherPlayer());
            ReflectionTestUtils.setField(report, "reviewNote", "Checked private note");
            reports.flush(); entities.clear();
            var reloaded = reports.findByIdAndPlayerId(id, fixture.player()).orElseThrow();
            assertThat(reloaded.getDescription()).isEqualTo("Wrong wording\nPlease check");
            assertThat(reloaded.getQuestionVersionId()).isEqualTo(fixture.version());
            assertThat(reloaded.getStatus()).isEqualTo(QuestionReportStatus.valueOf(state));
            assertThat(reloaded.getRevision()).isEqualTo(1);
            assertThat(reloaded.getReviewNote()).isEqualTo("Checked private note");
        });
    }

    @Test void reportReferencesPreventDeletionOfItsSavedOpeningAndVersion() {
        save();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_presentation_commands WHERE id=?", fixture.opening()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM question_versions WHERE id=?", fixture.version()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test void lockRefreshesPreloadedReportAfterObservedH2Wait() throws Exception {
        UUID id = save();
        var preloaded = new CountDownLatch(1); var changed = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var reader = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                var stale = reports.findByIdAndPlayerId(id, fixture.player()).orElseThrow();
                assertThat(stale.getStatus()).isEqualTo(QuestionReportStatus.OPEN);
                preloaded.countDown(); waitFor(changed);
                var fresh = reports.lockCurrent(id).orElseThrow();
                assertThat(fresh).isSameAs(stale);
                assertThat(fresh.getStatus()).isEqualTo(QuestionReportStatus.RESOLVED);
                assertThat(fresh.getReviewNote()).isEqualTo("Committed review");
                return fresh.getRevision();
            }));
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                waitFor(preloaded);
                jdbc.update("UPDATE question_reports SET status='RESOLVED',revision=1,reviewed_at=?,reviewer_player_id=?,review_note='Committed review' WHERE id=?",
                        QuestionReportFixtures.AT.plusSeconds(3), fixture.otherPlayer(), id);
                changed.countDown(); waitFor(release);
            }));
            waitFor(changed);
            await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(reader.get(5, TimeUnit.SECONDS)).isEqualTo(1L);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
