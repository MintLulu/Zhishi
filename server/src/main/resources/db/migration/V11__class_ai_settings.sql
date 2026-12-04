CREATE TABLE class_ai_settings (
    class_id CHAR(36) PRIMARY KEY,
    provider_user_id CHAR(36) NOT NULL,
    protocol VARCHAR(40) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    model VARCHAR(200) NOT NULL,
    key_ciphertext VARBINARY(4096) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    generation CHAR(36) NOT NULL,
    CONSTRAINT fk_class_ai_settings_class FOREIGN KEY (class_id) REFERENCES school_class(id) ON DELETE CASCADE,
    CONSTRAINT fk_class_ai_settings_provider FOREIGN KEY (provider_user_id) REFERENCES app_user(id) ON DELETE CASCADE
);
