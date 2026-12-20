-- Cross-player leaderboard filters by immutable rule, timing, terminal phase and completion window.
-- Preserve existing history/lifecycle indexes and all stored results.
CREATE INDEX idx_game_sessions_leaderboard
    ON game_sessions(rule_set_id, mode, phase, timer_enabled, finished_at, player_id);
