-- H2 uses portable constraints from V1. PostgreSQL additionally validates key syntax.
ALTER TABLE question_versions ADD CONSTRAINT ck_concept_key
    CHECK (REGEXP_LIKE(concept_key, '^[a-z0-9_]+(\.[a-z0-9_]+)*$'));
