package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.GameExpertPanelUse;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GamePhoneFriendUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.repository.projection.AdminStatisticsSnapshot;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameScoringService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** Actual scalar aggregate/event-time/fan-out/transaction boundaries in the shared offline H2 context. */
class AdminStatisticsRepositoryTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(32 * 86400L);
    private static final Instant START = NOW;
    private static final Instant END = NOW.plusSeconds(86400);
    @Autowired private AdminStatisticsRepository statistics;
    @Autowired private GameSessionRepository games;
    private final List<UUID> players = new ArrayList<>();
    private final List<UUID> sessions = new ArrayList<>();
    private final List<UUID> advisors = new ArrayList<>();
    private final List<UUID> responseIds = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final List<AdvisorResponse> experts = new ArrayList<>();
    private AdvisorResponse phone;
    private UUID guest;
    private UUID player;
    private UUID admin;
    private UUID locked;
    private UUID rule;
    private UUID historicalRule;
    private long category;
    private long subcategory;

    @BeforeEach void fixtures() {
        guest = actor("GUEST"); player = actor("PLAYER"); admin = actor("ADMIN"); locked = actor("LOCKED");
        rule = rule(null, 100L);
        historicalRule = rule(UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155"), 900L);
        jdbc.update("INSERT INTO categories(code) VALUES ('F40_3_COUNTS')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F40_3_COUNTS'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F40_3_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, time(BASE), time(BASE));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = number == 1 ? UUID.fromString("19e86e6b-f946-4eb2-94fd-5b32dafdf226") : id(BASE);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Private fixture','A','B','C','D','B','Private explanation',?,?,?)
                    """, version, question, number, category, subcategory, "statistics_" + number, "a".repeat(64), time(BASE));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "statistics_" + number));
        }
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var reviewer = entities.find(Player.class, admin).getAccount();
            for (int i = 0; i < 3; i++) {
                var advisor = new Advisor("Statistics expert " + i, BASE); entities.persist(advisor); advisors.add(advisor.getId());
                var response = new AdvisorResponse(advisor, entities.getReference(QuestionVersion.class, selected.getFirst().versionId()),
                        AdvisorResponseRole.ASK_EXPERTS, "B", "Private expert advice", BASE);
                response.approve(reviewer, BASE); entities.persist(response); experts.add(response); responseIds.add(response.getId());
                if (i == 0) {
                    phone = new AdvisorResponse(advisor, response.getQuestionVersion(), AdvisorResponseRole.PHONE_A_FRIEND, "B", "Private phone advice", BASE);
                    phone.approve(reviewer, BASE); entities.persist(phone); responseIds.add(phone.getId());
                }
            }
        });
    }

    private UUID id(Instant at) { return UuidCreator.getTimeOrderedEpoch(at); }
    private java.time.OffsetDateTime time(Instant at) { return at.atOffset(ZoneOffset.UTC); }
    private UUID actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Statistics " + role, AvatarCode.AVATAR_01, BASE);
            if (!role.equals("GUEST")) {
                var account = new Account(player.getId() + "@statistics.test", "fixture-hash", role.equals("ADMIN") ? AccountRole.ADMIN : AccountRole.PLAYER, BASE);
                if (role.equals("LOCKED")) account.changeStatus(AccountStatus.LOCKED, BASE);
                entities.persist(account); player.linkAccount(account, BASE);
            }
            entities.persist(player); players.add(player.getId()); return player.getId();
        });
    }
    private UUID rule(UUID legacyId, long score) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var rule = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(score, true), new GameRuleRequest.Level(score * 3, false)),
                    10, 120, true, true, true), BASE);
            // Represents an existing v4 rule without rewriting any persisted key.
            if (legacyId != null) ReflectionTestUtils.setField(rule, "id", legacyId);
            entities.persist(rule); return rule.getId();
        });
    }
    private GameSession create(UUID owner, UUID ruleId, boolean timed, Instant at) {
        var game = new GameSession(entities.getReference(Player.class, owner), entities.getReference(GameRuleSet.class, ruleId),
                timed, id(at), selected, at);
        sessions.add(game.getId()); games.insert(game); games.flush(); return game;
    }
    private UUID open(GameSession game, int number, Instant at) {
        game.present(number, at, at.plusSeconds(10));
        var receipt = new GamePresentationCommand(game, id(at), GamePresentationAction.OPEN_QUESTION, at);
        entities.persist(receipt); return receipt.getId();
    }
    private void activate(GameSession game, int number, Instant at) {
        open(game, number, at);
        game.startAnswering(at.plusSeconds(1), game.isTimerEnabled() ? at.plusSeconds(31) : null);
    }
    private void answer(GameSession game, GameAnswerOutcome outcome, Instant at, Instant recorded) {
        boolean correct = outcome == GameAnswerOutcome.CORRECT;
        var score = new GameScoringService().calculate(game.getRuleSet(), game.getCurrentQuestionNumber(), correct);
        var answer = new GameAnswer(game, correct ? "B" : outcome == GameAnswerOutcome.TIMEOUT ? null : "A", "B", outcome,
                score.score(), score.guaranteedScore(), score.won(), at, recorded);
        entities.persist(answer); game.applyAnswer(answer); games.flush();
    }
    private void finished(UUID owner, boolean timed, GameSessionResult result, Instant end) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            Instant start = end.minusSeconds(result == GameSessionResult.INACTIVITY ? 123 : 10);
            var game = create(owner, rule, timed, start);
            if (result == GameSessionResult.ABANDONED) game.finishAbandoned(end);
            else {
                activate(game, 1, start);
                if (result == GameSessionResult.LOST) answer(game, GameAnswerOutcome.WRONG, end, end);
                else {
                    answer(game, GameAnswerOutcome.CORRECT, start.plusSeconds(3), start.plusSeconds(3));
                    switch (result) {
                        case WON -> { activate(game, 2, start.plusSeconds(4)); answer(game, GameAnswerOutcome.CORRECT, end, end); }
                        case STOPPED -> game.finishStopped(end);
                        case INACTIVITY -> game.finishInactivity(game.getInactivityExpiresAt());
                        default -> throw new AssertionError(result);
                    }
                }
            }
            games.flush();
        });
    }
    private void timeout(Instant effective, Instant recorded) { timeout(rule, effective, recorded); }
    private void timeout(UUID ruleId, Instant effective, Instant recorded) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = create(guest, ruleId, true, effective.minusSeconds(60));
            open(game, 1, effective.minusSeconds(31)); game.startAnswering(effective.minusSeconds(30), effective);
            answer(game, GameAnswerOutcome.TIMEOUT, effective, recorded);
        });
    }
    private record Run(UUID game, UUID firstReport, UUID secondReport) {}
    private Run fullRun(UUID owner, UUID ruleId, boolean timed, Instant start) {
        return fullRun(owner, ruleId, timed, start, start.plusSeconds(8), start.plusSeconds(10), start.plusSeconds(11));
    }
    private Run fullRun(UUID owner, UUID ruleId, boolean timed, Instant start, Instant created, Instant reviewed, Instant dismissed) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = create(owner, ruleId, timed, start);
            UUID firstOpen = open(game, 1, start.plusSeconds(1));
            // Extra unrelated request receipts must not inflate successful use counters.
            entities.persist(new GamePresentationCommand(game, id(start), GamePresentationAction.OPEN_QUESTION, start.plusSeconds(1)));
            game.startAnswering(start.plusSeconds(2), timed ? start.plusSeconds(32) : null);
            var version = selected.getFirst().versionId();
            var fifty = new GameFiftyFiftyUse(game, version, List.of("A", "C"), start.plusSeconds(3)); entities.persist(fifty);
            entities.persist(new GameAudienceUse(game, version, "B", Map.of("A", 0, "B", 70, "C", 0, "D", 30), fifty, start.plusSeconds(3)));
            entities.persist(new GamePhoneFriendUse(game, version, phone, start.plusSeconds(3)));
            entities.persist(new GameExpertPanelUse(game, version, experts, start.plusSeconds(3)));
            answer(game, GameAnswerOutcome.CORRECT, start.plusSeconds(4), start.plusSeconds(4));
            UUID secondOpen = open(game, 2, start.plusSeconds(5));
            game.startAnswering(start.plusSeconds(6), timed ? start.plusSeconds(36) : null);
            answer(game, GameAnswerOutcome.CORRECT, start.plusSeconds(7), start.plusSeconds(7));
            var first = new QuestionReport(owner, game.getId(), 1, version, firstOpen, id(created), "Private report one", created);
            var second = new QuestionReport(owner, game.getId(), 2, selected.get(1).versionId(), secondOpen, id(created), "Private report two", created);
            reportsInsertAndReview(first, QuestionReportStatus.RESOLVED, reviewed);
            reportsInsertAndReview(second, QuestionReportStatus.DISMISSED, dismissed);
            games.flush(); return new Run(game.getId(), first.getId(), second.getId());
        });
    }
    private void reportsInsertAndReview(QuestionReport report, QuestionReportStatus target, Instant at) {
        entities.persist(report); entities.flush(); report.review(target, admin, "Private review", at);
    }

    @AfterEach void cleanup() {
        for (UUID session : sessions) {
            jdbc.update("DELETE FROM question_reports WHERE session_id=?", session);
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", session);
            for (String table : List.of("game_expert_panel_uses", "game_phone_friend_uses", "game_audience_uses", "game_fifty_fifty_uses", "game_answers")) {
                jdbc.update("DELETE FROM " + table + " WHERE session_id=?", session);
            }
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id=?
                    """, session);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", session);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", session);
        }
        for (UUID response : responseIds) jdbc.update("DELETE FROM advisor_responses WHERE id=?", response);
        for (UUID advisor : advisors) jdbc.update("DELETE FROM advisors WHERE id=?", advisor);
        for (var candidate : selected) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", candidate.questionId());
            jdbc.update("DELETE FROM questions WHERE id=?", candidate.questionId());
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
        for (UUID id : Arrays.asList(rule, historicalRule)) if (id != null) {
            jdbc.update("DELETE FROM game_rule_levels WHERE rule_set_id=?", id);
            jdbc.update("DELETE FROM game_rule_tiers WHERE rule_set_id=?", id);
            jdbc.update("DELETE FROM game_rule_sets WHERE id=?", id);
        }
        for (UUID owner : players) {
            var accounts = jdbc.queryForList("SELECT account_id FROM players WHERE id=? AND account_id IS NOT NULL", UUID.class, owner);
            jdbc.update("DELETE FROM players WHERE id=?", owner);
            for (UUID account : accounts) jdbc.update("DELETE FROM accounts WHERE id=?", account);
        }
    }

    private List<AdminStatisticsSnapshot> aggregate(UUID scope, Instant start, Instant end) {
        return new TransactionTemplate(transactions).execute(tx -> statistics.aggregate(scope, start, end));
    }
    private List<Long> metrics(AdminStatisticsSnapshot row) {
        return List.of(row.sessionsCreated(), row.sessionsFinished(), row.sessionsWon(), row.sessionsLost(), row.sessionsStopped(), row.sessionsAbandoned(), row.sessionsInactivity(),
                row.answersTotal(), row.answersCorrect(), row.answersWrong(), row.answersTimeout(),
                row.lifelinesTotal(), row.lifelinesFiftyFifty(), row.lifelinesAskAudience(), row.lifelinesPhoneAFriend(), row.lifelinesAskExperts(),
                row.reportsCreated(), row.reportsReviewed(), row.reportsResolved(), row.reportsDismissed());
    }
    private void counts(AdminStatisticsSnapshot row, long... expected) {
        assertThat(expected).hasSize(20);
        assertThat(metrics(row)).containsExactlyElementsOf(Arrays.stream(expected).boxed().toList());
    }
    private void zeros(AdminStatisticsSnapshot row) { assertThat(metrics(row)).allMatch(value -> value == 0); }

    @Test void emptyDatabaseAndMissingRuleAlwaysReturnTwoOrderedZeroGroups() {
        var all = aggregate(null, null, null);
        assertThat(all).extracting(AdminStatisticsSnapshot::timerEnabled).containsExactly(true, false);
        all.forEach(this::zeros);
        aggregate(UUID.fromString("00000000-0000-0000-0000-000000000001"), START, END).forEach(this::zeros);
        aggregate(historicalRule, null, null).forEach(this::zeros);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void multipleAnswersFourUsesAndReportsAreCountedOnceWithoutJoinInflation(boolean timed) {
        fullRun(player, rule, timed, NOW); var before = snapshot();
        var all = aggregate(null, null, null);
        counts(all.get(timed ? 0 : 1), 1,1,1,0,0,0,0, 2,2,0,0, 4,1,1,1,1, 2,2,1,1);
        zeros(all.get(timed ? 1 : 0));
        assertThat(aggregate(rule, null, null)).isEqualTo(all);
        assertThat(aggregate(null, null, null)).isEqualTo(all); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void eachLifelineColumnKeepsItsOwnDifferentCountWithoutRequiringFinalAnswers() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var owners = List.of(guest, player, admin, locked);
            for (int i = 0; i < owners.size(); i++) {
                var game = create(owners.get(i), rule, true, NOW); activate(game, 1, NOW);
                var version = selected.getFirst().versionId(); var at = NOW.plusSeconds(2);
                var fifty = new GameFiftyFiftyUse(game, version, List.of("A", "C"), at); entities.persist(fifty);
                if (i >= 1) entities.persist(new GameAudienceUse(game, version, "B", Map.of("A", 0, "B", 70, "C", 0, "D", 30), fifty, at));
                if (i >= 2) entities.persist(new GamePhoneFriendUse(game, version, phone, at));
                if (i >= 3) entities.persist(new GameExpertPanelUse(game, version, experts, at));
            }
        });
        var all = aggregate(rule, null, null);
        counts(all.getFirst(), 4,0,0,0,0,0,0, 0,0,0,0, 10,4,3,2,1, 0,0,0,0); zeros(all.getLast());
    }

    @Test void allPersistedOwnerKindsRemainCountedAfterGuestUpgradeAndAccountLockChanges() {
        finished(guest, true, GameSessionResult.ABANDONED, NOW);
        finished(player, true, GameSessionResult.ABANDONED, NOW);
        finished(admin, false, GameSessionResult.ABANDONED, NOW);
        finished(locked, false, GameSessionResult.ABANDONED, NOW);
        var before = aggregate(null, null, null);
        counts(before.getFirst(), 2,2,0,0,0,2,0, 0,0,0,0, 0,0,0,0,0, 0,0,0,0);
        counts(before.getLast(), 2,2,0,0,0,2,0, 0,0,0,0, 0,0,0,0,0, 0,0,0,0);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var account = new Account("upgraded@statistics.test", "hash", AccountRole.PLAYER, NOW); entities.persist(account);
            entities.find(Player.class, guest).linkAccount(account, NOW);
            entities.find(Player.class, player).getAccount().changeStatus(AccountStatus.LOCKED, NOW);
        });
        assertThat(aggregate(null, null, null)).isEqualTo(before);
    }

    @Test void fiveFinalResultsAndAllAnswerOutcomesExcludeUnfinishedFromFinishedCounts() {
        for (var result : GameSessionResult.values()) finished(player, true, result, NOW);
        timeout(NOW, NOW.plusSeconds(10));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            create(player, rule, true, NOW);
            var active = create(guest, rule, false, NOW); activate(active, 1, NOW);
        });
        var before = snapshot(); var all = aggregate(null, null, null);
        counts(all.getFirst(), 7,6,1,2,1,1,1, 6,4,1,1, 0,0,0,0,0, 0,0,0,0);
        counts(all.getLast(), 1,0,0,0,0,0,0, 0,0,0,0, 0,0,0,0,0, 0,0,0,0);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void explicitHistoricalRuleFiltersEveryEventSourceAndNeverUsesCurrentActivation() {
        fullRun(player, rule, true, NOW); fullRun(guest, historicalRule, false, NOW);
        var filtered = aggregate(historicalRule, null, null);
        zeros(filtered.getFirst()); counts(filtered.getLast(), 1,1,1,0,0,0,0, 2,2,0,0, 4,1,1,1,1, 2,2,1,1);
        assertThat(historicalRule.version()).isEqualTo(4);
        assertThat(aggregate(null, null, null).getFirst().sessionsCreated()).isEqualTo(1);
        assertThat(aggregate(rule, null, null).getLast().sessionsCreated()).isZero();
    }

    @Test void commonEventWindowIncludesStartExcludesEndAndDoesNotFilterByParentCreation() {
        fullRun(player, rule, true, START.minusSeconds(3));
        fullRun(guest, historicalRule, true, END.minusSeconds(3));
        var included = aggregate(rule, START, END);
        counts(included.getFirst(), 0,1,1,0,0,0,0, 2,2,0,0, 4,1,1,1,1, 2,2,1,1); zeros(included.getLast());
        var excluded = aggregate(historicalRule, START, END);
        counts(excluded.getFirst(), 1,0,0,0,0,0,0, 0,0,0,0, 0,0,0,0,0, 0,0,0,0); zeros(excluded.getLast());
    }

    @Test void effectiveAnswerAndFinishTimeControlsDelayedTimeoutNotRecordingTime() {
        timeout(START.minusSeconds(1), START.plusSeconds(1));
        timeout(historicalRule, START, END.plusSeconds(10));
        aggregate(rule, START, END).forEach(this::zeros);
        var all = aggregate(historicalRule, START, END);
        counts(all.getFirst(), 0,1,0,1,0,0,0, 1,0,0,1, 0,0,0,0,0, 0,0,0,0); zeros(all.getLast());
    }

    @Test void creationAndFinishHaveIndependentInclusiveStartAndExclusiveEnd() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var createdInside = create(player, rule, true, START); createdInside.finishAbandoned(END);
            var finishedInside = create(guest, rule, false, START.minusSeconds(1)); finishedInside.finishAbandoned(START);
            create(player, rule, true, END);
        });
        var all = aggregate(rule, START, END);
        counts(all.getFirst(), 1,0,0,0,0,0,0, 0,0,0,0, 0,0,0,0,0, 0,0,0,0);
        counts(all.getLast(), 0,1,0,0,0,1,0, 0,0,0,0, 0,0,0,0,0, 0,0,0,0);
    }

    @Test void reviewWindowIsIndependentOfReportCreationAndUsesExclusiveEnd() {
        fullRun(player, rule, false, START.minusSeconds(30), START.minusSeconds(10), START, END);
        var all = aggregate(null, START, END);
        zeros(all.getFirst()); counts(all.getLast(), 0,0,0,0,0,0,0, 0,0,0,0, 0,0,0,0,0, 0,1,1,0);
    }

    @Test void reportAttributionStaysWithOriginTimingAndRuleWhenSamePlayerPlaysAgain() {
        fullRun(player, rule, true, NOW);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var next = create(player, historicalRule, false, NOW.plusSeconds(20)); next.finishAbandoned(NOW.plusSeconds(21));
        });
        var original = aggregate(rule, null, null); assertThat(original.getFirst().reportsCreated()).isEqualTo(2); zeros(original.getLast());
        var subsequent = aggregate(historicalRule, null, null); zeros(subsequent.getFirst());
        assertThat(subsequent.getLast().sessionsCreated()).isEqualTo(1); assertThat(subsequent.getLast().reportsCreated()).isZero();
    }

    @Test void jdbcSeesOwnFlushedJpaWritesButOtherConnectionDoesNotAndRollbackRestoresAllRows() {
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            create(player, rule, true, NOW); games.flush();
            assertThat(statistics.aggregate(rule, null, null).getFirst().sessionsCreated()).isEqualTo(1);
            var separate = new TransactionTemplate(transactions); separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            assertThat(separate.execute(other -> statistics.aggregate(rule, null, null)).getFirst().sessionsCreated()).isZero();
            tx.setRollbackOnly();
        });
        aggregate(rule, null, null).forEach(this::zeros); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void onePreparedStatementKeepsBothTimingGroupsOnSameViewAcrossInterveningCommit() {
        var proxy = spy(jdbc); var once = new AtomicBoolean();
        doAnswer(call -> {
            String sql = call.getArgument(0); PreparedStatementSetter setter = call.getArgument(1);
            RowMapper<AdminStatisticsSnapshot> mapper = call.getArgument(2);
            return jdbc.query(sql, setter, (rows, number) -> {
                if (once.compareAndSet(false, true)) {
                    var separate = new TransactionTemplate(transactions); separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                    separate.executeWithoutResult(tx -> {
                        var one = create(player, rule, true, NOW); one.finishAbandoned(NOW.plusSeconds(1));
                        var two = create(guest, rule, false, NOW); two.finishAbandoned(NOW.plusSeconds(1));
                    });
                }
                return mapper.mapRow(rows, number);
            });
        }).when(proxy).query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class));
        var result = new TransactionTemplate(transactions).execute(tx -> new AdminStatisticsRepository(proxy).aggregate(null, null, null));
        result.forEach(this::zeros);
        verify(proxy, times(1)).query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)); verifyNoMoreInteractions(proxy);
        var after = aggregate(null, null, null); assertThat(after.getFirst().sessionsCreated()).isEqualTo(1); assertThat(after.getLast().sessionsCreated()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"start-only", "end-only", "equal", "reversed"})
    void invalidInternalBoundsFailBeforeAnySql(String shape) {
        var mock = org.mockito.Mockito.mock(JdbcTemplate.class);
        Instant start = shape.equals("end-only") ? null : START;
        Instant end = switch (shape) { case "start-only" -> null; case "equal" -> START; case "reversed" -> START.minusSeconds(1); default -> END; };
        assertThatThrownBy(() -> new AdminStatisticsRepository(mock).aggregate(null, start, end)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mock);
    }
}
