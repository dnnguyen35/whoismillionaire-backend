-- No characters or scripts are seeded. Approval is an explicit administrator operation.
CREATE TABLE advisors (
    id UUID PRIMARY KEY,
    display_name VARCHAR(100) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_advisor_name CHECK (LENGTH(TRIM(display_name)) > 0),
    CONSTRAINT ck_advisor_time CHECK (updated_at >= created_at),
    CONSTRAINT ck_advisor_revision CHECK (revision >= 0)
);

-- Every revision is a separate identity; services preserve text and bindings once inserted.
CREATE TABLE advisor_responses (
    id UUID PRIMARY KEY,
    advisor_id UUID NOT NULL,
    question_version_id UUID NOT NULL,
    role VARCHAR(24) NOT NULL,
    suggested_option VARCHAR(1) NOT NULL,
    content_text VARCHAR(4000) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    approved_by_account_id UUID,
    approved_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_advisor_response_advisor FOREIGN KEY (advisor_id) REFERENCES advisors(id) ON DELETE RESTRICT,
    CONSTRAINT fk_advisor_response_question_version FOREIGN KEY (question_version_id) REFERENCES question_versions(id) ON DELETE RESTRICT,
    CONSTRAINT fk_advisor_response_approver FOREIGN KEY (approved_by_account_id) REFERENCES accounts(id) ON DELETE RESTRICT,
    CONSTRAINT ck_advisor_response_role CHECK (role IN ('PHONE_A_FRIEND', 'ASK_EXPERTS')),
    CONSTRAINT ck_advisor_response_option CHECK (suggested_option IN ('A', 'B', 'C', 'D')),
    CONSTRAINT ck_advisor_response_text CHECK (LENGTH(TRIM(content_text)) > 0),
    CONSTRAINT ck_advisor_response_status CHECK (status IN ('DRAFT', 'APPROVED', 'DISABLED')),
    CONSTRAINT ck_advisor_response_time CHECK (updated_at >= created_at),
    CONSTRAINT ck_advisor_response_revision CHECK (revision >= 0),
    CONSTRAINT ck_advisor_response_approval CHECK (
        ((approved_by_account_id IS NULL AND approved_at IS NULL)
         OR (approved_by_account_id IS NOT NULL AND approved_at IS NOT NULL
             AND approved_at >= created_at AND updated_at >= approved_at))
        AND ((status = 'DRAFT' AND approved_by_account_id IS NULL AND approved_at IS NULL)
             OR (status = 'APPROVED' AND approved_by_account_id IS NOT NULL AND approved_at IS NOT NULL)
             OR status = 'DISABLED')
    )
);

CREATE INDEX idx_advisors_created ON advisors(created_at, id);
CREATE INDEX idx_advisor_responses_lookup ON advisor_responses(question_version_id, role, suggested_option, status, advisor_id, id);
CREATE INDEX idx_advisor_responses_advisor ON advisor_responses(advisor_id, created_at, id);
