-- Preserve V1-V25 history. A fixed-size panel is stored atomically as one immutable row.
CREATE TABLE game_expert_panel_uses (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    question_version_id UUID NOT NULL,
    timer_enabled BOOLEAN NOT NULL,
    role VARCHAR(24) NOT NULL,
    advisor_one_id UUID NOT NULL,
    response_one_id UUID NOT NULL,
    suggested_option_one VARCHAR(1) NOT NULL,
    advisor_two_id UUID NOT NULL,
    response_two_id UUID NOT NULL,
    suggested_option_two VARCHAR(1) NOT NULL,
    advisor_three_id UUID NOT NULL,
    response_three_id UUID NOT NULL,
    suggested_option_three VARCHAR(1) NOT NULL,
    used_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_game_expert_panel_session UNIQUE (session_id),
    CONSTRAINT uq_game_expert_panel_receipt UNIQUE (id, session_id, question_number, timer_enabled, used_at),
    CONSTRAINT fk_game_expert_panel_question FOREIGN KEY (session_id, question_number, question_version_id)
        REFERENCES game_session_questions(session_id, question_number, question_version_id) ON DELETE RESTRICT,
    CONSTRAINT fk_game_expert_panel_timing FOREIGN KEY (session_id, timer_enabled)
        REFERENCES game_sessions(id, timer_enabled) ON DELETE RESTRICT,
    CONSTRAINT fk_game_expert_panel_response_one FOREIGN KEY (response_one_id, advisor_one_id, question_version_id, role, suggested_option_one)
        REFERENCES advisor_responses(id, advisor_id, question_version_id, role, suggested_option) ON DELETE RESTRICT,
    CONSTRAINT ck_game_expert_panel_option_one CHECK (suggested_option_one IN ('A', 'B', 'C', 'D')),
    CONSTRAINT fk_game_expert_panel_response_two FOREIGN KEY (response_two_id, advisor_two_id, question_version_id, role, suggested_option_two)
        REFERENCES advisor_responses(id, advisor_id, question_version_id, role, suggested_option) ON DELETE RESTRICT,
    CONSTRAINT ck_game_expert_panel_option_two CHECK (suggested_option_two IN ('A', 'B', 'C', 'D')),
    CONSTRAINT fk_game_expert_panel_response_three FOREIGN KEY (response_three_id, advisor_three_id, question_version_id, role, suggested_option_three)
        REFERENCES advisor_responses(id, advisor_id, question_version_id, role, suggested_option) ON DELETE RESTRICT,
    CONSTRAINT ck_game_expert_panel_option_three CHECK (suggested_option_three IN ('A', 'B', 'C', 'D')),
    CONSTRAINT ck_game_expert_panel_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_game_expert_panel_role CHECK (role = 'ASK_EXPERTS'),
    CONSTRAINT ck_game_expert_panel_distinct CHECK (
        advisor_one_id <> advisor_two_id AND advisor_one_id <> advisor_three_id AND advisor_two_id <> advisor_three_id)
);

ALTER TABLE game_presentation_commands ADD COLUMN expert_panel_id UUID;
ALTER TABLE game_presentation_commands ADD CONSTRAINT uq_game_command_expert_panel UNIQUE (expert_panel_id);
ALTER TABLE game_presentation_commands ADD CONSTRAINT fk_game_command_expert_panel
    FOREIGN KEY (expert_panel_id, session_id, question_number, timer_enabled, recorded_at)
    REFERENCES game_expert_panel_uses(id, session_id, question_number, timer_enabled, used_at) ON DELETE RESTRICT;
ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_action;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_action
    CHECK (action IN ('OPEN_QUESTION', 'START_ANSWERING', 'SUBMIT_ANSWER', 'STOP', 'ABANDON', 'FIFTY_FIFTY', 'ASK_AUDIENCE', 'PHONE_A_FRIEND', 'ASK_EXPERTS'));

ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_game_presentation_command_result;
ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_game_presentation_command_result CHECK (
    (expert_panel_id IS NULL AND (

    (phone_friend_id IS NULL AND (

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

    ))
    OR (action = 'PHONE_A_FRIEND' AND phone_friend_id IS NOT NULL
        AND audience_id IS NULL AND fifty_fifty_id IS NULL
        AND timer_enabled IS NOT NULL AND question_number IS NOT NULL AND phase = 'QUESTION_ACTIVE'
        AND presented_at IS NOT NULL AND presentation_expires_at IS NOT NULL
        AND answer_started_at IS NOT NULL AND answer_started_at >= presented_at
        AND answer_started_at <= presentation_expires_at AND recorded_at >= answer_started_at
        AND ((timer_enabled AND expires_at IS NOT NULL AND expires_at > answer_started_at AND recorded_at < expires_at)
             OR (NOT timer_enabled AND expires_at IS NULL))
        AND selected_option IS NULL AND answer_id IS NULL AND exit_from_phase IS NULL
        AND score IS NULL AND guaranteed_score IS NULL AND last_answered_at IS NULL
        AND inactivity_expires_at IS NULL AND result IS NULL AND finished_at IS NULL)

    ))
    OR (action = 'ASK_EXPERTS' AND expert_panel_id IS NOT NULL
        AND phone_friend_id IS NULL
        AND audience_id IS NULL AND fifty_fifty_id IS NULL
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
