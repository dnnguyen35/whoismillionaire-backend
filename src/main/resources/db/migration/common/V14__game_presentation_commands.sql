CREATE TABLE game_presentation_commands (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    request_id UUID NOT NULL,
    action VARCHAR(24) NOT NULL,
    question_number INTEGER NOT NULL,
    phase VARCHAR(24) NOT NULL,
    presented_at TIMESTAMP WITH TIME ZONE NOT NULL,
    presentation_expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    answer_started_at TIMESTAMP WITH TIME ZONE,
    expires_at TIMESTAMP WITH TIME ZONE,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_game_presentation_request UNIQUE (session_id, request_id),
    CONSTRAINT fk_game_presentation_command_question
        FOREIGN KEY (session_id, question_number)
        REFERENCES game_session_questions(session_id, question_number) ON DELETE RESTRICT,
    CONSTRAINT ck_game_presentation_command_action
        CHECK (action IN ('OPEN_QUESTION', 'START_ANSWERING')),
    CONSTRAINT ck_game_presentation_command_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_game_presentation_command_window CHECK (
        presentation_expires_at > presented_at AND recorded_at >= presented_at
    ),
    CONSTRAINT ck_game_presentation_command_result CHECK (
        (phase = 'PRESENTING' AND action = 'OPEN_QUESTION'
            AND answer_started_at IS NULL AND expires_at IS NULL)
        OR (phase = 'QUESTION_ACTIVE' AND answer_started_at IS NOT NULL
            AND answer_started_at >= presented_at AND answer_started_at <= presentation_expires_at
            AND recorded_at >= answer_started_at
            AND (expires_at IS NULL OR expires_at > answer_started_at))
    )
);
