-- A stop without an idle deadline retains the previous answer time, if any.
ALTER TABLE game_sessions DROP CONSTRAINT ck_game_session_answer_time;
ALTER TABLE game_sessions ADD CONSTRAINT ck_game_session_answer_time CHECK (
    last_answered_at IS NULL OR (last_answered_at >= created_at
        AND (answer_started_at IS NULL OR last_answered_at >= answer_started_at
             OR phase IN ('PRESENTING', 'QUESTION_ACTIVE')
             OR (phase = 'FINISHED' AND result IS NOT NULL AND (result = 'ABANDONED'
                 OR (result = 'STOPPED' AND inactivity_expires_at IS NULL)))))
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
             OR (result = 'STOPPED' AND (
                 (inactivity_expires_at IS NOT NULL AND last_answered_at IS NOT NULL
                  AND finished_at < inactivity_expires_at)
                 OR (inactivity_expires_at IS NULL AND answer_started_at IS NOT NULL
                     AND (NOT timer_enabled OR (expires_at IS NOT NULL AND finished_at < expires_at))
                     AND ((current_question_number = 1 AND last_answered_at IS NULL AND score = 0)
                          OR (current_question_number > 1 AND last_answered_at IS NOT NULL
                              AND last_answered_at <= presented_at)))))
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
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result = 'INACTIVITY'
        AND inactivity_expires_at IS NOT NULL)
    OR (phase IN ('CREATED', 'PRESENTING', 'QUESTION_ACTIVE') AND inactivity_expires_at IS NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result IN ('WON', 'LOST') AND inactivity_expires_at IS NULL)
    OR (phase = 'FINISHED' AND result IS NOT NULL AND result IN ('ABANDONED', 'STOPPED'))
);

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
        AND ((action = 'STOP' AND result = 'STOPPED'
              AND (exit_from_phase = 'BETWEEN_QUESTIONS'
                   OR (exit_from_phase = 'QUESTION_ACTIVE'
                       AND ((question_number = 1 AND last_answered_at IS NULL AND score = 0)
                            OR (question_number > 1 AND last_answered_at IS NOT NULL
                                AND last_answered_at <= presented_at)))))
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
