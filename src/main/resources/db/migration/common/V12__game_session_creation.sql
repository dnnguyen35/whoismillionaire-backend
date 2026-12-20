CREATE TABLE game_sessions (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL,
    rule_set_id UUID NOT NULL,
    mode VARCHAR(16) NOT NULL,
    timer_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    create_request_id UUID NOT NULL,
    active_player_id UUID,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_game_session_player FOREIGN KEY (player_id) REFERENCES players(id) ON DELETE RESTRICT,
    CONSTRAINT fk_game_session_rule FOREIGN KEY (rule_set_id) REFERENCES game_rule_sets(id) ON DELETE RESTRICT,
    CONSTRAINT uq_game_session_create_request UNIQUE (player_id, create_request_id),
    CONSTRAINT uq_game_session_active_player UNIQUE (active_player_id),
    CONSTRAINT ck_game_session_active_owner CHECK (active_player_id IS NULL OR active_player_id = player_id),
    CONSTRAINT ck_game_session_mode CHECK (mode IN ('CHALLENGE')),
    CONSTRAINT ck_game_session_revision CHECK (revision >= 0)
);

CREATE INDEX idx_game_sessions_player_created ON game_sessions(player_id, created_at, id);

-- Composite target keeps saved question/version pairs consistent without changing old values.
ALTER TABLE question_versions ADD CONSTRAINT uq_question_version_identity UNIQUE (id, question_id);

CREATE TABLE game_session_questions (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    question_id BIGINT NOT NULL,
    question_version_id UUID NOT NULL,
    CONSTRAINT fk_game_question_session FOREIGN KEY (session_id) REFERENCES game_sessions(id) ON DELETE RESTRICT,
    CONSTRAINT fk_game_question_version FOREIGN KEY (question_version_id, question_id)
        REFERENCES question_versions(id, question_id) ON DELETE RESTRICT,
    CONSTRAINT uq_game_question_number UNIQUE (session_id, question_number),
    CONSTRAINT uq_game_question_identity UNIQUE (session_id, question_id),
    CONSTRAINT uq_game_question_version UNIQUE (session_id, question_version_id),
    CONSTRAINT ck_game_question_number CHECK (question_number BETWEEN 1 AND 100)
);
