ALTER TABLE game_rule_sets ADD COLUMN system_key VARCHAR(64);
ALTER TABLE game_rule_sets ADD CONSTRAINT uq_game_rule_system_key UNIQUE (system_key);
