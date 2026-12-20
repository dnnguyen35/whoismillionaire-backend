-- Preserve existing identities, answers, deadlines and receipts. No data rewrite.
ALTER TABLE game_sessions DROP CONSTRAINT ck_game_phase_timing;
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
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result = 'ABANDONED'
        AND answer_started_at IS NULL AND expires_at IS NULL
        AND ((current_question_number IS NULL AND presented_at IS NULL AND presentation_expires_at IS NULL
              AND last_answered_at IS NULL)
             OR (current_question_number IS NOT NULL AND presented_at IS NOT NULL
                 AND presentation_expires_at IS NOT NULL)))
);

-- A later presentation/answering window can retain the previous question's answer time after abandonment.
ALTER TABLE game_sessions DROP CONSTRAINT ck_game_session_answer_time;
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_answer_time CHECK (
    last_answered_at IS NULL OR (last_answered_at >= created_at
        AND (answer_started_at IS NULL OR last_answered_at >= answer_started_at
             OR phase IN ('PRESENTING', 'QUESTION_ACTIVE')
             OR (phase = 'FINISHED' AND result IS NOT NULL AND result = 'ABANDONED')))
);

ALTER TABLE game_sessions DROP CONSTRAINT ck_game_session_result;
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_result CHECK (
    (phase = 'CREATED' AND score = 0 AND guaranteed_score = 0
        AND last_answered_at IS NULL AND result IS NULL AND finished_at IS NULL)
    OR (phase IN ('PRESENTING', 'QUESTION_ACTIVE') AND result IS NULL AND finished_at IS NULL)
    OR (phase = 'BETWEEN_QUESTIONS' AND last_answered_at IS NOT NULL
        AND result IS NULL AND finished_at IS NULL)
    OR (phase = 'FINISHED' AND active_player_id IS NULL AND result IS NOT NULL AND finished_at IS NOT NULL
        AND finished_at >= created_at
        AND (presented_at IS NULL OR finished_at >= presented_at)
        AND (answer_started_at IS NULL OR finished_at >= answer_started_at)
        AND (last_answered_at IS NULL OR finished_at >= last_answered_at)
        AND ((result IN ('WON', 'LOST') AND last_answered_at IS NOT NULL
              AND finished_at = last_answered_at AND (result = 'WON' OR score = guaranteed_score))
             OR (result = 'INACTIVITY' AND last_answered_at IS NOT NULL AND inactivity_expires_at IS NOT NULL
                 AND finished_at = inactivity_expires_at AND score = guaranteed_score)
             OR (result = 'STOPPED' AND last_answered_at IS NOT NULL AND inactivity_expires_at IS NOT NULL
                 AND finished_at < inactivity_expires_at)
             OR (result = 'ABANDONED' AND score = guaranteed_score
                 AND (last_answered_at IS NOT NULL OR score = 0)
                 AND ((inactivity_expires_at IS NOT NULL AND last_answered_at IS NOT NULL
                       AND answer_started_at IS NOT NULL AND finished_at < inactivity_expires_at)
                      OR (inactivity_expires_at IS NULL
                          AND ((answer_started_at IS NULL
                                AND (presentation_expires_at IS NULL OR finished_at < presentation_expires_at))
                               OR (answer_started_at IS NOT NULL
                                   AND (NOT timer_enabled OR (expires_at IS NOT NULL AND finished_at < expires_at)))))))))
);

ALTER TABLE game_sessions DROP CONSTRAINT ck_game_inactivity_phase;
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_inactivity_phase CHECK (
    (phase = 'BETWEEN_QUESTIONS' AND inactivity_expires_at IS NOT NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result IN ('INACTIVITY', 'STOPPED')
        AND inactivity_expires_at IS NOT NULL)
    OR (phase IN ('CREATED', 'PRESENTING', 'QUESTION_ACTIVE') AND inactivity_expires_at IS NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result IN ('WON', 'LOST') AND inactivity_expires_at IS NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result = 'ABANDONED')
);

-- Same command namespace; nullable question/window supports abandonment before first open.
ALTER TABLE game_presentation_commands ALTER COLUMN question_number DROP NOT NULL;
ALTER TABLE game_presentation_commands ALTER COLUMN presented_at DROP NOT NULL;
ALTER TABLE game_presentation_commands ALTER COLUMN presentation_expires_at DROP NOT NULL;
ALTER TABLE game_presentation_commands ADD COLUMN exit_from_phase VARCHAR(24);
ALTER TABLE game_presentation_commands ADD COLUMN timer_enabled BOOLEAN;
ALTER TABLE game_presentation_commands ADD COLUMN score BIGINT;
ALTER TABLE game_presentation_commands ADD COLUMN guaranteed_score BIGINT;
ALTER TABLE game_presentation_commands ADD COLUMN last_answered_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_presentation_commands ADD COLUMN inactivity_expires_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_presentation_commands ADD COLUMN result VARCHAR(16);
ALTER TABLE game_presentation_commands ADD COLUMN finished_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE game_presentation_commands ADD CONSTRAINT fk_game_command_session
    FOREIGN KEY (session_id) REFERENCES game_sessions(id) ON DELETE RESTRICT;
ALTER TABLE game_presentation_commands ADD CONSTRAINT fk_game_command_timing
    FOREIGN KEY (session_id, timer_enabled) REFERENCES game_sessions(id, timer_enabled) ON DELETE RESTRICT;

ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_action;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_action
    CHECK (action IN ('OPEN_QUESTION', 'START_ANSWERING', 'SUBMIT_ANSWER', 'STOP', 'ABANDON'));
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_window;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_window CHECK (
    (presented_at IS NULL AND presentation_expires_at IS NULL AND action = 'ABANDON')
    OR (presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND presentation_expires_at > presented_at AND recorded_at >= presented_at)
);
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_result;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_result CHECK (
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
);
