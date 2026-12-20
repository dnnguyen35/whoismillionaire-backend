CREATE TABLE game_rule_activations (
    mode VARCHAR(16) PRIMARY KEY,
    rule_set_id UUID,
    activated_at TIMESTAMP WITH TIME ZONE,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_rule_activation_set FOREIGN KEY (rule_set_id) REFERENCES game_rule_sets(id) ON DELETE RESTRICT,
    CONSTRAINT ck_rule_activation_mode CHECK (mode IN ('CHALLENGE')),
    CONSTRAINT ck_rule_activation_state CHECK (
        (rule_set_id IS NULL AND activated_at IS NULL AND revision = 0)
        OR (rule_set_id IS NOT NULL AND activated_at IS NOT NULL AND revision > 0))
);

-- Mode metadata only: no rules are created or activated by migration/startup.
INSERT INTO game_rule_activations (mode) VALUES ('CHALLENGE');
