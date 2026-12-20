-- History reads finalized owned CHALLENGE metadata by business completion time.
-- Preserve all existing rows, receipts and indexes.
CREATE INDEX idx_game_sessions_history
    ON game_sessions(player_id, mode, phase, finished_at DESC, id DESC);
