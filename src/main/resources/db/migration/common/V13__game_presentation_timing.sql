ALTER TABLE game_sessions ADD COLUMN phase VARCHAR(24) NOT NULL DEFAULT 'CREATED';
ALTER TABLE game_sessions ADD COLUMN current_question_number INTEGER;
ALTER TABLE game_sessions ADD COLUMN presented_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_sessions ADD COLUMN presentation_expires_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_sessions ADD COLUMN answer_started_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_sessions ADD COLUMN expires_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE game_sessions ADD CONSTRAINT fk_game_current_question
    FOREIGN KEY (id, current_question_number)
    REFERENCES game_session_questions(session_id, question_number) ON DELETE RESTRICT;

ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_phase
    CHECK (phase IN ('CREATED', 'PRESENTING', 'QUESTION_ACTIVE'));

ALTER TABLE game_sessions ADD CONSTRAINT ck_game_presentation_window CHECK (
    (presented_at IS NULL AND presentation_expires_at IS NULL)
    OR (presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND presented_at >= created_at AND presentation_expires_at > presented_at)
);

ALTER TABLE game_sessions ADD CONSTRAINT ck_game_phase_timing CHECK (
    (phase = 'CREATED' AND current_question_number IS NULL
        AND presented_at IS NULL AND presentation_expires_at IS NULL
        AND answer_started_at IS NULL AND expires_at IS NULL)
    OR (phase = 'PRESENTING' AND active_player_id IS NOT NULL AND current_question_number IS NOT NULL
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NULL AND expires_at IS NULL)
    OR (phase = 'QUESTION_ACTIVE' AND active_player_id IS NOT NULL AND current_question_number IS NOT NULL
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NOT NULL
        AND answer_started_at >= presented_at AND answer_started_at <= presentation_expires_at
        AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at)
            OR (NOT timer_enabled AND expires_at IS NULL)))
);
