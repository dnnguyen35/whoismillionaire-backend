package com.whoisthegambleking.backend.support;

import com.github.f4b6a3.uuid.UuidCreator;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Small persisted fixture usable on standalone V28 and the shared ORM context. */
public record QuestionReportFixtures(UUID player, UUID otherPlayer, UUID game, UUID otherGame,
        UUID version, UUID replacementVersion, UUID opening, UUID start, long question, long category, long subcategory, UUID rule) {
    public static final Instant NOW = Instant.parse("2026-12-12T04:00:00Z");
    public static final OffsetDateTime AT = OffsetDateTime.parse("2026-12-12T04:00:00Z");
    public static UUID id() { return UuidCreator.getTimeOrderedEpoch(NOW); }

    public static QuestionReportFixtures seed(JdbcTemplate jdbc) {
        UUID player = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
        UUID other = id(); UUID rule = id(); UUID game = id(); UUID otherGame = id();
        UUID version = UUID.fromString("19e86e6b-f946-4eb2-94fd-5b32dafdf226");
        UUID replacement = id(); UUID opening = id(); UUID start = id();
        String code = "F39_2_" + rule;
        jdbc.update("INSERT INTO players(id,nickname,created_at,updated_at) VALUES (?,'Reporter',?,?),(?,'Other',?,?)", player, AT, AT, other, AT, AT);
        jdbc.update("INSERT INTO categories(code) VALUES (?)", code);
        long category = jdbc.queryForObject("SELECT id FROM categories WHERE code=?", Long.class, code);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'REPORT')", category);
        long subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',2,?,?)", code, AT, AT);
        long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, code);
        for (int number = 1; number <= 2; number++) {
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,?,1,1,?,?,'VN','Saved version','A','B','C','D','B','Private explanation','report.fixture',?,?)
                    """, number == 1 ? version : replacement, question, number, category, subcategory, "a".repeat(64), AT);
        }
        jdbc.update("""
                INSERT INTO game_rule_sets(id,question_count,presentation_seconds,inactivity_seconds,
                    timed_allowed,untimed_allowed,default_timer_enabled,created_at)
                VALUES (?,1,10,120,TRUE,TRUE,TRUE,?)
                """, rule, AT);
        for (UUID session : new UUID[]{game, otherGame}) {
            jdbc.update("INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,created_at) VALUES (?,?,?,'CHALLENGE',TRUE,?,?)",
                    session, session.equals(game) ? player : other, rule, id(), AT);
            jdbc.update("INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,1,?,?)", id(), session, question, version);
        }
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,recorded_at)
                VALUES (?,?,?,'OPEN_QUESTION',1,'PRESENTING',?,?,?)
                """, opening, game, id(), AT, AT.plusSeconds(10), AT);
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,answer_started_at,expires_at,recorded_at)
                VALUES (?,?,?,'START_ANSWERING',1,'QUESTION_ACTIVE',?,?,?,?,?)
                """, start, game, id(), AT, AT.plusSeconds(10), AT.plusSeconds(1), AT.plusSeconds(31), AT.plusSeconds(1));
        return new QuestionReportFixtures(player, other, game, otherGame, version, replacement, opening, start, question, category, subcategory, rule);
    }

    public void remove(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM question_reports WHERE player_id IN (?,?)", player, otherPlayer);
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (?,?)", game, otherGame);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (?,?)", game, otherGame);
        jdbc.update("DELETE FROM game_sessions WHERE id IN (?,?)", game, otherGame);
        jdbc.update("DELETE FROM game_rule_sets WHERE id=?", rule);
        jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
        jdbc.update("DELETE FROM questions WHERE id=?", question);
        jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
        jdbc.update("DELETE FROM players WHERE id IN (?,?)", player, otherPlayer);
    }
}
