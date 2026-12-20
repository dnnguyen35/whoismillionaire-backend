UPDATE game_sessions SET inactivity_expires_at = DATEADD('SECOND',
    (SELECT r.inactivity_seconds FROM game_rule_sets r WHERE r.id = game_sessions.rule_set_id), last_answered_at)
WHERE phase = 'BETWEEN_QUESTIONS';

ALTER TABLE game_sessions ADD CONSTRAINT ck_game_inactivity_phase CHECK (
    (phase = 'BETWEEN_QUESTIONS' AND inactivity_expires_at IS NOT NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result = 'INACTIVITY' AND inactivity_expires_at IS NOT NULL)
    OR (phase IN ('CREATED', 'PRESENTING', 'QUESTION_ACTIVE') AND inactivity_expires_at IS NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result IN ('WON', 'LOST') AND inactivity_expires_at IS NULL)
);
