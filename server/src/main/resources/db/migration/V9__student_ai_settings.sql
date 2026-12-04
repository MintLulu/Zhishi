CREATE TABLE student_ai_settings (
    user_id CHAR(36) PRIMARY KEY,
    protocol VARCHAR(40) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    model VARCHAR(200) NOT NULL,
    key_ciphertext VARBINARY(4096) NOT NULL,
    CONSTRAINT fk_student_ai_settings_user FOREIGN KEY (user_id) REFERENCES app_user(id) ON DELETE CASCADE
);
