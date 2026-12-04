CREATE TABLE ai_settings_transport (
    actor_id CHAR(36) NOT NULL,
    target VARCHAR(48) NOT NULL,
    kid CHAR(36) NOT NULL,
    private_ciphertext VARBINARY(4096) NOT NULL,
    expires_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (actor_id, target),
    INDEX ai_settings_transport_target (target),
    INDEX ai_settings_transport_expiry (expires_at),
    CONSTRAINT fk_ai_settings_transport_actor FOREIGN KEY (actor_id) REFERENCES app_user(id) ON DELETE CASCADE
);
