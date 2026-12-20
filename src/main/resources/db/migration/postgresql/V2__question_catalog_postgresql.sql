ALTER TABLE question_versions ADD CONSTRAINT ck_concept_key
    CHECK (concept_key ~ '^[a-z0-9_]+(\.[a-z0-9_]+)*$');
