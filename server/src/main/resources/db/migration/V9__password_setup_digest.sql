ALTER TABLE app_user
    ADD COLUMN password_setup_digest CHAR(64) NULL;
