-- Moderation notices point to the moderated post; comment notices also carry comment_id.
-- V10's post_id IS NULL condition contradicted the notice writer and blocked report resolution.
ALTER TABLE notices DROP CHECK ck_notice_scope,
    ADD CONSTRAINT ck_notice_scope CHECK (
        (kind='ANNOUNCEMENT' AND class_id IS NOT NULL AND author_id IS NOT NULL AND recipient_id IS NULL AND post_id IS NULL AND comment_id IS NULL AND report_id IS NULL)
        OR (kind IN ('COMMENT','REPLY') AND recipient_id IS NOT NULL AND post_id IS NOT NULL AND comment_id IS NOT NULL AND report_id IS NULL)
        OR (kind='REPORT_RESULT' AND recipient_id IS NOT NULL AND report_id IS NOT NULL AND post_id IS NULL AND comment_id IS NULL)
        OR (kind='MODERATION' AND recipient_id IS NOT NULL AND post_id IS NOT NULL AND report_id IS NULL)
    );
