CREATE TABLE password_reset_tokens (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL,
    credential_hash CHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    consumed_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT fk_password_reset_account FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT uq_password_reset_hash UNIQUE (credential_hash),
    CONSTRAINT ck_password_reset_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_password_reset_consumed CHECK (consumed_at IS NULL OR consumed_at >= created_at)
);
CREATE INDEX idx_password_reset_account ON password_reset_tokens(account_id, id);

CREATE TABLE password_mail_outbox (
    id UUID PRIMARY KEY,
    reset_token_id UUID NOT NULL,
    encrypted_credential VARCHAR(256),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    delivered_at TIMESTAMP WITH TIME ZONE,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_password_mail_token FOREIGN KEY (reset_token_id) REFERENCES password_reset_tokens(id) ON DELETE RESTRICT,
    CONSTRAINT uq_password_mail_token UNIQUE (reset_token_id),
    CONSTRAINT ck_password_mail_payload CHECK (
        (delivered_at IS NULL AND encrypted_credential IS NOT NULL AND CHAR_LENGTH(encrypted_credential) > 0)
        OR (delivered_at IS NOT NULL AND encrypted_credential IS NULL)),
    CONSTRAINT ck_password_mail_attempts CHECK (attempts BETWEEN 0 AND 5),
    CONSTRAINT ck_password_mail_next CHECK (next_attempt_at >= created_at),
    CONSTRAINT ck_password_mail_delivered CHECK (delivered_at IS NULL OR delivered_at >= created_at),
    CONSTRAINT ck_password_mail_revision CHECK (revision >= 0)
);
CREATE INDEX idx_password_mail_due ON password_mail_outbox(delivered_at, next_attempt_at, id);
