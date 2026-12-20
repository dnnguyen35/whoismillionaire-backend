ALTER TABLE accounts ADD COLUMN signup_id UUID;
ALTER TABLE accounts ADD COLUMN signup_owner_hash CHAR(64);
ALTER TABLE accounts ADD COLUMN email_verified_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE accounts ADD CONSTRAINT uq_accounts_signup UNIQUE (signup_id);
ALTER TABLE accounts ADD CONSTRAINT ck_accounts_signup_receipt CHECK (
    (signup_id IS NULL AND signup_owner_hash IS NULL AND email_verified_at IS NULL)
    OR (signup_id IS NOT NULL AND signup_owner_hash IS NOT NULL AND email_verified_at IS NOT NULL
        AND CHAR_LENGTH(TRIM(signup_owner_hash)) = 64 AND email_verified_at >= created_at)
);
