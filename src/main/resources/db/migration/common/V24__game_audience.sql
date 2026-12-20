-- Preserve all V1-V23 identities, original polls, deadlines and shared request IDs.
ALTER TABLE question_versions ADD CONSTRAINT uq_question_version_correct_answer UNIQUE (id, correct_answer);
ALTER TABLE game_fifty_fifty_uses ADD CONSTRAINT uq_game_fifty_fifty_snapshot
    UNIQUE (id, session_id, question_number, question_version_id, timer_enabled, eliminated_option_one, eliminated_option_two);

CREATE TABLE game_audience_uses (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    question_version_id UUID NOT NULL,
    timer_enabled BOOLEAN NOT NULL,
    correct_option CHAR(1) NOT NULL,
    percentage_a INTEGER NOT NULL,
    percentage_b INTEGER NOT NULL,
    percentage_c INTEGER NOT NULL,
    percentage_d INTEGER NOT NULL,
    fifty_fifty_id UUID,
    eliminated_option_one VARCHAR(1),
    eliminated_option_two VARCHAR(1),
    used_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_game_audience_session UNIQUE (session_id),
    CONSTRAINT uq_game_audience_receipt UNIQUE (id, session_id, question_number, timer_enabled, used_at),
    CONSTRAINT fk_game_audience_question FOREIGN KEY (session_id, question_number, question_version_id)
        REFERENCES game_session_questions(session_id, question_number, question_version_id) ON DELETE RESTRICT,
    CONSTRAINT fk_game_audience_timing FOREIGN KEY (session_id, timer_enabled)
        REFERENCES game_sessions(id, timer_enabled) ON DELETE RESTRICT,
    CONSTRAINT fk_game_audience_correct FOREIGN KEY (question_version_id, correct_option)
        REFERENCES question_versions(id, correct_answer) ON DELETE RESTRICT,
    CONSTRAINT fk_game_audience_fifty_fifty
        FOREIGN KEY (fifty_fifty_id, session_id, question_number, question_version_id, timer_enabled, eliminated_option_one, eliminated_option_two)
        REFERENCES game_fifty_fifty_uses(id, session_id, question_number, question_version_id, timer_enabled, eliminated_option_one, eliminated_option_two) ON DELETE RESTRICT,
    CONSTRAINT ck_game_audience_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_game_audience_range CHECK (
        percentage_a BETWEEN 0 AND 100 AND percentage_b BETWEEN 0 AND 100
        AND percentage_c BETWEEN 0 AND 100 AND percentage_d BETWEEN 0 AND 100),
    CONSTRAINT ck_game_audience_total CHECK (percentage_a + percentage_b + percentage_c + percentage_d = 100),
    CONSTRAINT ck_game_audience_correct CHECK (
        (correct_option = 'A' AND percentage_a > percentage_b AND percentage_a > percentage_c AND percentage_a > percentage_d)
        OR (correct_option = 'B' AND percentage_b > percentage_a AND percentage_b > percentage_c AND percentage_b > percentage_d)
        OR (correct_option = 'C' AND percentage_c > percentage_a AND percentage_c > percentage_b AND percentage_c > percentage_d)
        OR (correct_option = 'D' AND percentage_d > percentage_a AND percentage_d > percentage_b AND percentage_d > percentage_c)),
    CONSTRAINT ck_game_audience_eliminations CHECK (
        (fifty_fifty_id IS NULL AND eliminated_option_one IS NULL AND eliminated_option_two IS NULL)
        OR (fifty_fifty_id IS NOT NULL AND eliminated_option_one IS NOT NULL AND eliminated_option_two IS NOT NULL
            AND eliminated_option_one IN ('A', 'B', 'C', 'D') AND eliminated_option_two IN ('A', 'B', 'C', 'D')
            AND eliminated_option_one < eliminated_option_two
            AND correct_option NOT IN (eliminated_option_one, eliminated_option_two)
            AND CASE eliminated_option_one WHEN 'A' THEN percentage_a WHEN 'B' THEN percentage_b
                WHEN 'C' THEN percentage_c WHEN 'D' THEN percentage_d END = 0
            AND CASE eliminated_option_two WHEN 'A' THEN percentage_a WHEN 'B' THEN percentage_b
                WHEN 'C' THEN percentage_c WHEN 'D' THEN percentage_d END = 0
            AND CASE correct_option WHEN 'A' THEN percentage_a WHEN 'B' THEN percentage_b
                WHEN 'C' THEN percentage_c WHEN 'D' THEN percentage_d END >= 51))
);

ALTER TABLE game_presentation_commands ADD COLUMN audience_id UUID;
ALTER TABLE game_presentation_commands ADD CONSTRAINT uq_game_command_audience UNIQUE (audience_id);
ALTER TABLE game_presentation_commands ADD CONSTRAINT fk_game_command_audience
    FOREIGN KEY (audience_id, session_id, question_number, timer_enabled, recorded_at)
    REFERENCES game_audience_uses(id, session_id, question_number, timer_enabled, used_at) ON DELETE RESTRICT;

ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_action;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_action
    CHECK (action IN ('OPEN_QUESTION', 'START_ANSWERING', 'SUBMIT_ANSWER', 'STOP', 'ABANDON', 'FIFTY_FIFTY', 'ASK_AUDIENCE'));

-- V23 result branches remain intact; old commands cannot acquire a new audience payload.
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_result;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_result CHECK (
    (audience_id IS NULL AND (
    (fifty_fifty_id IS NULL AND (
    (action IN ('OPEN_QUESTION', 'START_ANSWERING', 'SUBMIT_ANSWER')
        AND question_number IS NOT NULL AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND exit_from_phase IS NULL AND timer_enabled IS NULL AND score IS NULL AND guaranteed_score IS NULL
        AND last_answered_at IS NULL AND inactivity_expires_at IS NULL AND result IS NULL AND finished_at IS NULL
        AND ((action IN ('OPEN_QUESTION', 'START_ANSWERING') AND selected_option IS NULL AND answer_id IS NULL
              AND ((phase = 'PRESENTING' AND action = 'OPEN_QUESTION'
                    AND answer_started_at IS NULL AND expires_at IS NULL)
                   OR (phase = 'QUESTION_ACTIVE' AND answer_started_at IS NOT NULL
                       AND answer_started_at >= presented_at AND answer_started_at <= presentation_expires_at
                       AND recorded_at >= answer_started_at
                       AND (expires_at IS NULL OR expires_at > answer_started_at))))
             OR (action = 'SUBMIT_ANSWER' AND selected_option IS NOT NULL AND selected_option IN ('A', 'B', 'C', 'D')
                 AND answer_id IS NOT NULL AND phase IN ('BETWEEN_QUESTIONS', 'FINISHED')
                 AND answer_started_at IS NOT NULL
                 AND answer_started_at >= presented_at AND answer_started_at <= presentation_expires_at
                 AND recorded_at >= answer_started_at
                 AND (expires_at IS NULL OR (expires_at > answer_started_at AND recorded_at < expires_at)))))
    OR (action IN ('STOP', 'ABANDON') AND phase = 'FINISHED' AND selected_option IS NULL AND answer_id IS NULL
        AND exit_from_phase IS NOT NULL AND timer_enabled IS NOT NULL
        AND score IS NOT NULL AND guaranteed_score IS NOT NULL
        AND score >= 0 AND guaranteed_score >= 0 AND guaranteed_score <= score
        AND result IS NOT NULL AND finished_at IS NOT NULL AND finished_at = recorded_at
        AND (last_answered_at IS NULL OR finished_at >= last_answered_at)
        AND ((action = 'STOP' AND result = 'STOPPED' AND exit_from_phase = 'BETWEEN_QUESTIONS')
             OR (action = 'ABANDON' AND result = 'ABANDONED' AND score = guaranteed_score
                 AND (last_answered_at IS NOT NULL OR score = 0)))
        AND ((exit_from_phase = 'CREATED' AND question_number IS NULL
              AND presented_at IS NULL AND presentation_expires_at IS NULL
              AND answer_started_at IS NULL AND expires_at IS NULL
              AND last_answered_at IS NULL AND inactivity_expires_at IS NULL)
             OR (exit_from_phase = 'PRESENTING' AND question_number IS NOT NULL
                 AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
                 AND answer_started_at IS NULL AND expires_at IS NULL AND inactivity_expires_at IS NULL
                 AND finished_at < presentation_expires_at)
             OR (exit_from_phase IN ('QUESTION_ACTIVE', 'BETWEEN_QUESTIONS') AND question_number IS NOT NULL
                 AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
                 AND answer_started_at IS NOT NULL
                 AND answer_started_at >= presented_at AND answer_started_at <= presentation_expires_at
                 AND finished_at >= answer_started_at
                 AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at)
                      OR (NOT timer_enabled AND expires_at IS NULL))
                 AND ((exit_from_phase = 'QUESTION_ACTIVE' AND inactivity_expires_at IS NULL
                       AND (NOT timer_enabled OR finished_at < expires_at))
                      OR (exit_from_phase = 'BETWEEN_QUESTIONS' AND last_answered_at IS NOT NULL
                          AND last_answered_at >= answer_started_at AND inactivity_expires_at IS NOT NULL
                          AND inactivity_expires_at > last_answered_at AND finished_at < inactivity_expires_at)))))
    ))
    OR (action = 'FIFTY_FIFTY' AND fifty_fifty_id IS NOT NULL AND timer_enabled IS NOT NULL
        AND question_number IS NOT NULL AND phase = 'QUESTION_ACTIVE'
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NOT NULL AND answer_started_at >= presented_at
        AND answer_started_at <= presentation_expires_at AND recorded_at >= answer_started_at
        AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at AND recorded_at < expires_at)
             OR (NOT timer_enabled AND expires_at IS NULL))
        AND selected_option IS NULL AND answer_id IS NULL AND exit_from_phase IS NULL
        AND score IS NULL AND guaranteed_score IS NULL AND last_answered_at IS NULL
        AND inactivity_expires_at IS NULL AND result IS NULL AND finished_at IS NULL)
    ))
    OR (action = 'ASK_AUDIENCE' AND audience_id IS NOT NULL AND fifty_fifty_id IS NULL
        AND timer_enabled IS NOT NULL AND question_number IS NOT NULL AND phase = 'QUESTION_ACTIVE'
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NOT NULL AND answer_started_at >= presented_at
        AND answer_started_at <= presentation_expires_at AND recorded_at >= answer_started_at
        AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at AND recorded_at < expires_at)
             OR (NOT timer_enabled AND expires_at IS NULL))
        AND selected_option IS NULL AND answer_id IS NULL AND exit_from_phase IS NULL
        AND score IS NULL AND guaranteed_score IS NULL AND last_answered_at IS NULL
        AND inactivity_expires_at IS NULL AND result IS NULL AND finished_at IS NULL)
);
