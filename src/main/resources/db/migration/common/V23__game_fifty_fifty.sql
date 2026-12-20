-- New immutable outcomes only; preserve all V1-V22 rows and shared command request IDs.
ALTER TABLE game_session_questions ADD CONSTRAINT uq_game_question_version_number
    UNIQUE (session_id, question_number, question_version_id);

CREATE TABLE game_fifty_fifty_uses (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    question_version_id UUID NOT NULL,
    timer_enabled BOOLEAN NOT NULL,
    eliminated_option_one VARCHAR(1) NOT NULL,
    eliminated_option_two VARCHAR(1) NOT NULL,
    used_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_game_fifty_fifty_session UNIQUE (session_id),
    CONSTRAINT uq_game_fifty_fifty_receipt UNIQUE (id, session_id, question_number, timer_enabled, used_at),
    CONSTRAINT fk_game_fifty_fifty_question FOREIGN KEY (session_id, question_number, question_version_id)
        REFERENCES game_session_questions(session_id, question_number, question_version_id) ON DELETE RESTRICT,
    CONSTRAINT fk_game_fifty_fifty_timing FOREIGN KEY (session_id, timer_enabled)
        REFERENCES game_sessions(id, timer_enabled) ON DELETE RESTRICT,
    CONSTRAINT ck_game_fifty_fifty_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_game_fifty_fifty_options CHECK (
        eliminated_option_one IN ('A', 'B', 'C', 'D')
        AND eliminated_option_two IN ('A', 'B', 'C', 'D')
        AND eliminated_option_one < eliminated_option_two)
);

ALTER TABLE game_presentation_commands ADD COLUMN fifty_fifty_id UUID;
ALTER TABLE game_presentation_commands ADD CONSTRAINT uq_game_command_fifty_fifty UNIQUE (fifty_fifty_id);
ALTER TABLE game_presentation_commands ADD CONSTRAINT fk_game_command_fifty_fifty
    FOREIGN KEY (fifty_fifty_id, session_id, question_number, timer_enabled, recorded_at)
    REFERENCES game_fifty_fifty_uses(id, session_id, question_number, timer_enabled, used_at) ON DELETE RESTRICT;

ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_action;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_action
    CHECK (action IN ('OPEN_QUESTION', 'START_ANSWERING', 'SUBMIT_ANSWER', 'STOP', 'ABANDON', 'FIFTY_FIFTY'));

-- Keep the V18 branches intact inside an absent-outcome guard; new receipts have their own shape.
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_result;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_result CHECK (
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
);
