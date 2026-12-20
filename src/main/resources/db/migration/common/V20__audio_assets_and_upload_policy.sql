-- The service creates the singleton policy explicitly using its Clock/UUIDv7.
-- No account, policy or audio is seeded on migration/startup.
CREATE TABLE audio_upload_policies (
    id UUID PRIMARY KEY,
    policy_key VARCHAR(16) NOT NULL DEFAULT 'AUDIO_UPLOAD',
    max_upload_bytes BIGINT NOT NULL DEFAULT 20971520,
    created_by_account_id UUID NOT NULL,
    updated_by_account_id UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_audio_upload_policy_key UNIQUE (policy_key),
    CONSTRAINT ck_audio_upload_policy_key CHECK (policy_key = 'AUDIO_UPLOAD'),
    CONSTRAINT ck_audio_upload_policy_bytes CHECK (max_upload_bytes > 0),
    CONSTRAINT ck_audio_upload_policy_time CHECK (updated_at >= created_at),
    CONSTRAINT ck_audio_upload_policy_revision CHECK (revision >= 0),
    CONSTRAINT fk_audio_upload_policy_creator FOREIGN KEY (created_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_upload_policy_updater FOREIGN KEY (updated_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT
);

-- The accepted limit is a historical snapshot, independent of later policy changes.
-- Services preserve bytes/bindings/metadata; SQL checks do not inspect physical MP3s.
CREATE TABLE audio_assets (
    id UUID PRIMARY KEY,
    advisor_response_id UUID NOT NULL,
    upload_policy_id UUID NOT NULL,
    storage_key VARCHAR(40) NOT NULL,
    content_type VARCHAR(32) NOT NULL,
    byte_size BIGINT NOT NULL,
    accepted_max_bytes BIGINT NOT NULL,
    duration_millis BIGINT NOT NULL,
    content_sha256 VARCHAR(64) NOT NULL,
    uploaded_by_account_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    approved_by_account_id UUID,
    approved_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_audio_asset_storage_key UNIQUE (storage_key),
    CONSTRAINT ck_audio_asset_storage_key CHECK (storage_key = CAST(id AS VARCHAR(36)) || '.mp3'),
    CONSTRAINT ck_audio_asset_type CHECK (content_type = 'audio/mpeg'),
    CONSTRAINT ck_audio_asset_size CHECK (accepted_max_bytes > 0 AND byte_size > 0 AND byte_size <= accepted_max_bytes),
    CONSTRAINT ck_audio_asset_duration CHECK (duration_millis > 0),
    CONSTRAINT ck_audio_asset_hash CHECK (LENGTH(content_sha256) = 64 AND content_sha256 = LOWER(content_sha256)),
    CONSTRAINT ck_audio_asset_status CHECK (status IN ('DRAFT', 'APPROVED', 'DISABLED')),
    CONSTRAINT ck_audio_asset_revision CHECK (revision >= 0),
    CONSTRAINT ck_audio_asset_time CHECK (updated_at >= created_at),
    CONSTRAINT ck_audio_asset_approval CHECK (
        ((approved_by_account_id IS NULL AND approved_at IS NULL)
         OR (approved_by_account_id IS NOT NULL AND approved_at IS NOT NULL
             AND approved_at >= created_at AND updated_at >= approved_at))
        AND ((status = 'DRAFT' AND approved_by_account_id IS NULL AND approved_at IS NULL)
             OR (status = 'APPROVED' AND approved_by_account_id IS NOT NULL AND approved_at IS NOT NULL)
             OR status = 'DISABLED')
    ),
    CONSTRAINT fk_audio_asset_response FOREIGN KEY (advisor_response_id) REFERENCES advisor_responses(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_asset_policy FOREIGN KEY (upload_policy_id) REFERENCES audio_upload_policies(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_asset_uploader FOREIGN KEY (uploaded_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_asset_approver FOREIGN KEY (approved_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT
);

CREATE INDEX idx_audio_assets_response_created ON audio_assets(advisor_response_id, created_at, id);
CREATE INDEX idx_audio_assets_lookup ON audio_assets(advisor_response_id, status, id);
