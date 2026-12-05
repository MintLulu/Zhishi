CREATE TABLE ai_byok_master_binding (
    id TINYINT UNSIGNED NOT NULL PRIMARY KEY,
    fingerprint BINARY(32),
    CONSTRAINT ck_ai_byok_master_binding_singleton CHECK (id = 1)
);
INSERT INTO ai_byok_master_binding(id, fingerprint) VALUES (1, NULL);
