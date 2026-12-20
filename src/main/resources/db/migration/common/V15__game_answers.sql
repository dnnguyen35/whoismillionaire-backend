-- Keep V12-V14 rows and command identities intact. Defaults describe runs with no answers yet.
ALTER TABLE game_sessions ADD COLUMN score BIGINT NOT NULL DEFAULT 0;
ALTER TABLE game_sessions ADD COLUMN guaranteed_score BIGINT NOT NULL DEFAULT 0;
ALTER TABLE game_sessions ADD COLUMN last_answered_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_sessions ADD COLUMN result VARCHAR(16);
ALTER TABLE game_sessions ADD COLUMN finished_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_sessions ADD CONSTRAINT uq_game_session_timing UNIQUE (id, timer_enabled);
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_scores
    CHECK (score >= 0 AND guaranteed_score >= 0 AND guaranteed_score <= score);

ALTER TABLE game_sessions DROP CONSTRAINT ck_game_session_phase;
ALTER TABLE game_sessions DROP CONSTRAINT ck_game_phase_timing;
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_phase
    CHECK (phase IN ('CREATED', 'PRESENTING', 'QUESTION_ACTIVE', 'BETWEEN_QUESTIONS', 'FINISHED'));
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_phase_timing CHECK (
    (phase = 'CREATED' AND current_question_number IS NULL
        AND presented_at IS NULL AND presentation_expires_at IS NULL
        AND answer_started_at IS NULL AND expires_at IS NULL)
    OR (phase = 'PRESENTING' AND active_player_id IS NOT NULL AND current_question_number IS NOT NULL
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NULL AND expires_at IS NULL)
    OR (phase IN ('QUESTION_ACTIVE', 'BETWEEN_QUESTIONS', 'FINISHED')
        AND current_question_number IS NOT NULL
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NOT NULL
        AND answer_started_at >= presented_at AND answer_started_at <= presentation_expires_at
        AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at)
            OR (NOT timer_enabled AND expires_at IS NULL))
        AND (phase = 'FINISHED' OR active_player_id IS NOT NULL))
);
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_answer_time CHECK (
    last_answered_at IS NULL OR (last_answered_at >= created_at
        AND (answer_started_at IS NULL OR last_answered_at >= answer_started_at
             OR phase IN ('PRESENTING', 'QUESTION_ACTIVE')))
);
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_result CHECK (
    (phase = 'CREATED' AND score = 0 AND guaranteed_score = 0
        AND last_answered_at IS NULL AND result IS NULL AND finished_at IS NULL)
    OR (phase IN ('PRESENTING', 'QUESTION_ACTIVE') AND result IS NULL AND finished_at IS NULL)
    OR (phase = 'BETWEEN_QUESTIONS' AND last_answered_at IS NOT NULL
        AND result IS NULL AND finished_at IS NULL)
    OR (phase = 'FINISHED' AND active_player_id IS NULL AND last_answered_at IS NOT NULL
        AND result IS NOT NULL AND result IN ('WON', 'LOST')
        AND finished_at IS NOT NULL AND finished_at = last_answered_at
        AND (result = 'WON' OR score = guaranteed_score))
);

CREATE TABLE game_answers (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    selected_option VARCHAR(1),
    correct_option VARCHAR(1) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    timer_enabled BOOLEAN NOT NULL,
    answer_started_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE,
    answered_at TIMESTAMP WITH TIME ZONE NOT NULL,
    score BIGINT NOT NULL,
    guaranteed_score BIGINT NOT NULL,
    phase VARCHAR(24) NOT NULL,
    won BOOLEAN NOT NULL,
    CONSTRAINT uq_game_answer_question UNIQUE (session_id, question_number),
    -- Receipt FK binds the payload, ownership and saved result to the same answer.
    CONSTRAINT uq_game_answer_receipt UNIQUE (id, session_id, question_number, selected_option, phase),
    CONSTRAINT fk_game_answer_question FOREIGN KEY (session_id, question_number)
        REFERENCES game_session_questions(session_id, question_number) ON DELETE RESTRICT,
    CONSTRAINT fk_game_answer_timing FOREIGN KEY (session_id, timer_enabled)
        REFERENCES game_sessions(id, timer_enabled) ON DELETE RESTRICT,
    CONSTRAINT ck_game_answer_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_game_answer_options CHECK (
        correct_option IN ('A', 'B', 'C', 'D')
        AND (selected_option IS NULL OR selected_option IN ('A', 'B', 'C', 'D'))),
    CONSTRAINT ck_game_answer_outcome CHECK (
        (outcome = 'CORRECT' AND selected_option IS NOT NULL AND selected_option = correct_option)
        OR (outcome = 'WRONG' AND selected_option IS NOT NULL AND selected_option <> correct_option)
        OR (outcome = 'TIMEOUT' AND selected_option IS NULL AND timer_enabled)),
    CONSTRAINT ck_game_answer_time CHECK (
        answered_at >= answer_started_at
        AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at
              AND ((outcome = 'TIMEOUT' AND answered_at >= expires_at)
                   OR (outcome <> 'TIMEOUT' AND answered_at < expires_at)))
             OR (NOT timer_enabled AND expires_at IS NULL))),
    CONSTRAINT ck_game_answer_score CHECK (score >= 0 AND guaranteed_score >= 0 AND guaranteed_score <= score),
    CONSTRAINT ck_game_answer_result CHECK (
        (outcome = 'CORRECT' AND ((phase = 'BETWEEN_QUESTIONS' AND NOT won) OR (phase = 'FINISHED' AND won)))
        OR (outcome IN ('WRONG', 'TIMEOUT') AND phase = 'FINISHED' AND NOT won AND score = guaranteed_score))
);

-- Legacy table name retained; one request namespace for presentation and answer commands.
ALTER TABLE game_presentation_commands ADD COLUMN selected_option VARCHAR(1);
ALTER TABLE game_presentation_commands ADD COLUMN answer_id UUID;
ALTER TABLE game_presentation_commands ADD CONSTRAINT fk_game_command_answer
    FOREIGN KEY (answer_id, session_id, question_number, selected_option, phase)
    REFERENCES game_answers(id, session_id, question_number, selected_option, phase) ON DELETE RESTRICT;
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_action;
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_result;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_action
    CHECK (action IN ('OPEN_QUESTION', 'START_ANSWERING', 'SUBMIT_ANSWER'));
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_result CHECK (
    (action IN ('OPEN_QUESTION', 'START_ANSWERING') AND selected_option IS NULL AND answer_id IS NULL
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
        AND (expires_at IS NULL OR (expires_at > answer_started_at AND recorded_at < expires_at)))
);
