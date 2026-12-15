-- Historical images must be reviewed before they can be served again.
ALTER TABLE images
    ADD COLUMN scan_state ENUM('PENDING','BLOCKED','CLEAN','BLURRED') NOT NULL DEFAULT 'PENDING',
    ADD COLUMN scan_time TIMESTAMP(3) NULL,
    ADD COLUMN scan_attempt CHAR(36) NULL,
    ADD COLUMN content_hash CHAR(64) NULL,
    ADD COLUMN scan_reason VARCHAR(32) NULL,
    ADD INDEX ix_image_retry(owner_id, content_hash, post_id);
