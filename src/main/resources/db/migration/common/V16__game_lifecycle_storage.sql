ALTER TABLE game_sessions ADD COLUMN inactivity_expires_at TIMESTAMP WITH TIME ZONE;

-- Legacy rows have no independent recording time. Preserve the known event time as their fallback.
ALTER TABLE game_answers ADD COLUMN recorded_at TIMESTAMP WITH TIME ZONE;
UPDATE game_answers SET recorded_at = answered_at;
ALTER TABLE game_answers ALTER COLUMN recorded_at SET NOT NULL;
ALTER TABLE game_answers ADD CONSTRAINT ck_game_answer_recorded_time CHECK (recorded_at >= answered_at);

ALTER TABLE game_sessions ADD CONSTRAINT ck_game_inactivity_window CHECK (
    inactivity_expires_at IS NULL
    OR (last_answered_at IS NOT NULL AND inactivity_expires_at > last_answered_at)
);

ALTER TABLE game_sessions DROP CONSTRAINT ck_game_session_result;
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_result CHECK (
    (phase = 'CREATED' AND score = 0 AND guaranteed_score = 0
        AND last_answered_at IS NULL AND result IS NULL AND finished_at IS NULL)
    OR (phase IN ('PRESENTING', 'QUESTION_ACTIVE') AND result IS NULL AND finished_at IS NULL)
    OR (phase = 'BETWEEN_QUESTIONS' AND last_answered_at IS NOT NULL
        AND result IS NULL AND finished_at IS NULL)
    OR (phase = 'FINISHED' AND active_player_id IS NULL AND last_answered_at IS NOT NULL
        AND result IS NOT NULL AND finished_at IS NOT NULL
        AND ((result IN ('WON', 'LOST') AND finished_at = last_answered_at
              AND (result = 'WON' OR score = guaranteed_score))
             OR (result = 'INACTIVITY' AND inactivity_expires_at IS NOT NULL
                 AND finished_at = inactivity_expires_at AND score = guaranteed_score)))
);

CREATE INDEX idx_game_sessions_presentation_due ON game_sessions(phase, presentation_expires_at, id);
CREATE INDEX idx_game_sessions_answer_due ON game_sessions(phase, timer_enabled, expires_at, id);
CREATE INDEX idx_game_sessions_inactivity_due ON game_sessions(phase, inactivity_expires_at, id);
