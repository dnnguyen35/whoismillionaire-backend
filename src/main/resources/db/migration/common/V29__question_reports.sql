-- Exact owner, saved version and durable opening evidence, without rewriting history.
ALTER TABLE game_sessions ADD CONSTRAINT uq_game_report_owner UNIQUE (id, player_id);
ALTER TABLE game_session_questions ADD CONSTRAINT uq_game_report_version
    UNIQUE (session_id, question_number, question_version_id);
ALTER TABLE game_presentation_commands ADD CONSTRAINT uq_game_report_encounter
    UNIQUE (id, session_id, question_number, action);

CREATE TABLE question_reports (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL,
    session_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    question_version_id UUID NOT NULL,
    encounter_command_id UUID NOT NULL,
    encounter_action VARCHAR(24) NOT NULL DEFAULT 'OPEN_QUESTION',
    request_id UUID NOT NULL,
    description VARCHAR(2000) NOT NULL,
    status VARCHAR(9) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    reviewed_at TIMESTAMP WITH TIME ZONE,
    reviewer_player_id UUID,
    review_note VARCHAR(1000),
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_question_report_request UNIQUE (player_id, request_id),
    CONSTRAINT uq_question_report_version UNIQUE (player_id, question_version_id),
    CONSTRAINT fk_question_report_owner FOREIGN KEY (session_id, player_id)
        REFERENCES game_sessions(id, player_id) ON DELETE RESTRICT,
    CONSTRAINT fk_question_report_version FOREIGN KEY (session_id, question_number, question_version_id)
        REFERENCES game_session_questions(session_id, question_number, question_version_id) ON DELETE RESTRICT,
    CONSTRAINT fk_question_report_encounter FOREIGN KEY (encounter_command_id, session_id, question_number, encounter_action)
        REFERENCES game_presentation_commands(id, session_id, question_number, action) ON DELETE RESTRICT,
    CONSTRAINT fk_question_report_reviewer FOREIGN KEY (reviewer_player_id) REFERENCES players(id) ON DELETE RESTRICT,
    CONSTRAINT ck_question_report_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_question_report_encounter CHECK (encounter_action = 'OPEN_QUESTION'),
    CONSTRAINT ck_question_report_description CHECK (CHAR_LENGTH(TRIM(description)) > 0),
    CONSTRAINT ck_question_report_revision CHECK (revision >= 0),
    CONSTRAINT ck_question_report_state CHECK (
        (status = 'OPEN' AND reviewed_at IS NULL AND reviewer_player_id IS NULL AND review_note IS NULL AND revision = 0)
        OR (status IN ('RESOLVED', 'DISMISSED') AND reviewed_at IS NOT NULL
            AND reviewed_at >= created_at AND reviewer_player_id IS NOT NULL
            AND review_note IS NOT NULL AND CHAR_LENGTH(TRIM(review_note)) > 0 AND revision = 1)
    )
);
CREATE INDEX idx_question_reports_owner_created ON question_reports(player_id, created_at DESC, id DESC);
CREATE INDEX idx_question_reports_status_created ON question_reports(status, created_at DESC, id DESC);
CREATE INDEX idx_question_reports_created ON question_reports(created_at DESC, id DESC);
CREATE INDEX idx_question_reports_version_created ON question_reports(question_version_id, created_at DESC, id DESC);
