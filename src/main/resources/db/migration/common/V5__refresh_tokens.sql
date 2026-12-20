CREATE TABLE refresh_tokens (
    id UUID PRIMARY KEY,
    family_id UUID NOT NULL,
    generation BIGINT NOT NULL,
    credential_hash CHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    used_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT fk_refresh_tokens_family FOREIGN KEY (family_id) REFERENCES auth_sessions(id) ON DELETE RESTRICT,
    CONSTRAINT uq_refresh_tokens_hash UNIQUE (credential_hash),
    CONSTRAINT uq_refresh_tokens_family_generation UNIQUE (family_id, generation),
    CONSTRAINT ck_refresh_tokens_generation CHECK (generation >= 0),
    CONSTRAINT ck_refresh_tokens_used_at CHECK (used_at IS NULL OR used_at >= created_at)
);
