-- Selection is separate from approval history. No legacy asset is approved or published here.
ALTER TABLE audio_assets ADD CONSTRAINT uq_audio_asset_response UNIQUE (id, advisor_response_id);

CREATE TABLE audio_publications (
    id UUID PRIMARY KEY,
    audio_asset_id UUID,
    updated_by_account_id UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_audio_publication_response FOREIGN KEY (id) REFERENCES advisor_responses(id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_publication_asset FOREIGN KEY (audio_asset_id, id)
        REFERENCES audio_assets(id, advisor_response_id) ON DELETE RESTRICT,
    CONSTRAINT fk_audio_publication_updater FOREIGN KEY (updated_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT ck_audio_publication_time CHECK (updated_at >= created_at),
    CONSTRAINT ck_audio_publication_revision CHECK (revision >= 0)
);

CREATE INDEX idx_audio_assets_review ON audio_assets(status, created_at, id);
