CREATE TABLE game_rule_sets (
    id UUID PRIMARY KEY,
    question_count INTEGER NOT NULL,
    presentation_seconds INTEGER NOT NULL,
    inactivity_seconds INTEGER NOT NULL,
    timed_allowed BOOLEAN NOT NULL,
    untimed_allowed BOOLEAN NOT NULL,
    default_timer_enabled BOOLEAN NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT ck_rules_question_count CHECK (question_count BETWEEN 1 AND 100),
    CONSTRAINT ck_rules_presentation CHECK (presentation_seconds BETWEEN 1 AND 300),
    CONSTRAINT ck_rules_inactivity CHECK (inactivity_seconds BETWEEN 1 AND 604800),
    CONSTRAINT ck_rules_timing CHECK (timed_allowed OR untimed_allowed),
    CONSTRAINT ck_rules_default_timing CHECK (
        (default_timer_enabled AND timed_allowed) OR (NOT default_timer_enabled AND untimed_allowed))
);

CREATE TABLE game_rule_tiers (
    id UUID PRIMARY KEY,
    rule_set_id UUID NOT NULL,
    tier INTEGER NOT NULL,
    question_count INTEGER NOT NULL,
    answer_seconds INTEGER NOT NULL,
    CONSTRAINT fk_rule_tier_set FOREIGN KEY (rule_set_id) REFERENCES game_rule_sets(id) ON DELETE RESTRICT,
    CONSTRAINT uq_rule_tier UNIQUE (rule_set_id, tier),
    CONSTRAINT ck_rule_tier CHECK (tier BETWEEN 1 AND 3),
    CONSTRAINT ck_rule_tier_count CHECK (question_count BETWEEN 0 AND 100),
    CONSTRAINT ck_rule_tier_answer CHECK (answer_seconds BETWEEN 1 AND 3600)
);

CREATE TABLE game_rule_levels (
    id UUID PRIMARY KEY,
    rule_set_id UUID NOT NULL,
    question_number INTEGER NOT NULL,
    score BIGINT NOT NULL,
    guaranteed BOOLEAN NOT NULL,
    CONSTRAINT fk_rule_level_set FOREIGN KEY (rule_set_id) REFERENCES game_rule_sets(id) ON DELETE RESTRICT,
    CONSTRAINT uq_rule_level UNIQUE (rule_set_id, question_number),
    CONSTRAINT ck_rule_level_number CHECK (question_number BETWEEN 1 AND 100),
    CONSTRAINT ck_rule_level_score CHECK (score > 0)
);
