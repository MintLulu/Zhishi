CREATE TABLE auth_session (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    access_digest CHAR(64) NOT NULL UNIQUE,
    refresh_digest CHAR(64) NOT NULL UNIQUE,
    access_expires TIMESTAMP(3) NOT NULL,
    refresh_expires TIMESTAMP(3) NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_session_user FOREIGN KEY (user_id) REFERENCES app_user(id)
);

CREATE INDEX ix_session_user ON auth_session(user_id, revoked);
CREATE INDEX ix_session_access_expires ON auth_session(access_expires);
