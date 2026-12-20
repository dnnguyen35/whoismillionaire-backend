-- Existing V20 assets retain their metadata; never invent a bucket for old objects.
ALTER TABLE audio_assets ADD CONSTRAINT uq_audio_asset_owner_response
    UNIQUE (id, advisor_response_id, uploaded_by_account_id);

CREATE TABLE audio_asset_locations (
    id UUID PRIMARY KEY,
    provider VARCHAR(8) NOT NULL,
    endpoint VARCHAR(255) NOT NULL,
    bucket VARCHAR(63) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_audio_location_asset FOREIGN KEY (id) REFERENCES audio_assets(id) ON DELETE RESTRICT,
    CONSTRAINT ck_audio_location_provider CHECK (provider = 'R2'),
    CONSTRAINT ck_audio_location_endpoint CHECK (LENGTH(TRIM(endpoint)) > 0),
    CONSTRAINT ck_audio_location_bucket CHECK (LENGTH(TRIM(bucket)) > 0),
    CONSTRAINT uq_audio_location_binding UNIQUE (id, endpoint, bucket)
);

CREATE TABLE audio_upload_tickets (
    id UUID PRIMARY KEY,
    uploaded_by_account_id UUID NOT NULL,
    auth_session_id UUID NOT NULL,
    advisor_response_id UUID NOT NULL,
    request_id UUID NOT NULL,
    endpoint VARCHAR(255) NOT NULL,
    bucket VARCHAR(63) NOT NULL,
    staging_key VARCHAR(48) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    completed_asset_id UUID,
    completed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_audio_ticket_request UNIQUE (uploaded_by_account_id, request_id),
    CONSTRAINT uq_audio_ticket_staging UNIQUE (endpoint, bucket, staging_key),
    CONSTRAINT uq_audio_ticket_result UNIQUE (completed_asset_id),
    CONSTRAINT ck_audio_ticket_endpoint CHECK (LENGTH(TRIM(endpoint)) > 0),
    CONSTRAINT ck_audio_ticket_bucket CHECK (LENGTH(TRIM(bucket)) > 0),
    CONSTRAINT ck_audio_ticket_staging CHECK (staging_key = 'staging/' || CAST(id AS VARCHAR(36)) || '.mp3'),
    CONSTRAINT ck_audio_ticket_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_audio_ticket_revision CHECK (revision >= 0),
    CONSTRAINT ck_audio_ticket_completion CHECK (
        (status = 'PENDING' AND completed_asset_id IS NULL AND completed_at IS NULL)
        OR (status = 'COMPLETED' AND completed_asset_id IS NOT NULL AND completed_at IS NOT NULL
            AND completed_at >= created_at AND completed_at < expires_at)
    ),
    CONSTRAINT fk_audio_ticket_uploader FOREIGN KEY (uploaded_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_ticket_family FOREIGN KEY (auth_session_id) REFERENCES auth_sessions(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_ticket_response FOREIGN KEY (advisor_response_id) REFERENCES advisor_responses(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_ticket_result_owner FOREIGN KEY (completed_asset_id, advisor_response_id, uploaded_by_account_id)
        REFERENCES audio_assets(id, advisor_response_id, uploaded_by_account_id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_ticket_result_location FOREIGN KEY (completed_asset_id, endpoint, bucket)
        REFERENCES audio_asset_locations(id, endpoint, bucket) ON DELETE RESTRICT
);

CREATE INDEX idx_audio_tickets_expiry ON audio_upload_tickets(status, expires_at, id);
CREATE INDEX idx_audio_tickets_family ON audio_upload_tickets(auth_session_id, id);
CREATE INDEX idx_audio_tickets_response ON audio_upload_tickets(advisor_response_id, created_at, id);
