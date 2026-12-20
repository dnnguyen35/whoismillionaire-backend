CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(16) NOT NULL DEFAULT 'PLAYER',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    revision BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    password_changed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_accounts_email UNIQUE (email),
    CONSTRAINT ck_accounts_email CHECK (CHAR_LENGTH(TRIM(email)) > 0 AND email = LOWER(TRIM(email))),
    CONSTRAINT ck_accounts_password_hash CHECK (CHAR_LENGTH(TRIM(password_hash)) > 0),
    CONSTRAINT ck_accounts_role CHECK (role IN ('PLAYER', 'ADMIN')),
    CONSTRAINT ck_accounts_status CHECK (status IN ('ACTIVE', 'LOCKED')),
    CONSTRAINT ck_accounts_revision CHECK (revision >= 0),
    CONSTRAINT ck_accounts_updated_at CHECK (updated_at >= created_at),
    CONSTRAINT ck_accounts_password_changed_at CHECK (password_changed_at >= created_at AND password_changed_at <= updated_at)
);

CREATE INDEX idx_accounts_status ON accounts(status, id);

CREATE TABLE players (
    id UUID PRIMARY KEY,
    account_id UUID,
    nickname VARCHAR(40) NOT NULL,
    avatar_code VARCHAR(16) NOT NULL DEFAULT 'AVATAR_01',
    revision BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_players_account UNIQUE (account_id),
    CONSTRAINT fk_players_account FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT ck_players_nickname CHECK (CHAR_LENGTH(TRIM(nickname)) BETWEEN 2 AND 40 AND nickname = TRIM(nickname)),
    CONSTRAINT ck_players_avatar CHECK (avatar_code IN (
        'AVATAR_01', 'AVATAR_02', 'AVATAR_03', 'AVATAR_04',
        'AVATAR_05', 'AVATAR_06', 'AVATAR_07', 'AVATAR_08',
        'AVATAR_09', 'AVATAR_10', 'AVATAR_11', 'AVATAR_12'
    )),
    CONSTRAINT ck_players_revision CHECK (revision >= 0),
    CONSTRAINT ck_players_updated_at CHECK (updated_at >= created_at)
);
