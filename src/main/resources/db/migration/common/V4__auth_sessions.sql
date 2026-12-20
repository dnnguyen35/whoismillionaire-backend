CREATE TABLE auth_sessions (
    id UUID PRIMARY KEY,
    player_id UUID NOT NULL,
    principal_type VARCHAR(8) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_auth_sessions_player FOREIGN KEY (player_id) REFERENCES players(id) ON DELETE RESTRICT,
    CONSTRAINT ck_auth_sessions_principal_type CHECK (principal_type IN ('GUEST', 'ACCOUNT')),
    CONSTRAINT ck_auth_sessions_expires_at CHECK (expires_at > created_at),
    CONSTRAINT ck_auth_sessions_revoked_at CHECK (revoked_at IS NULL OR revoked_at >= created_at),
    CONSTRAINT ck_auth_sessions_revision CHECK (revision >= 0)
);

CREATE INDEX idx_auth_sessions_player ON auth_sessions(player_id, id);
