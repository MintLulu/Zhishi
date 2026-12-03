ALTER TABLE posts
    ADD COLUMN active_record CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN state IN ('VISIBLE', 'HIDDEN') THEN record_id ELSE NULL END
    ) STORED,
    ADD UNIQUE INDEX uq_posts_active_record (owner_id, kind, active_record);

ALTER TABLE audit
    ADD INDEX ix_audit_target_action (target, action);

ALTER TABLE class_membership
    ADD INDEX ix_membership_class_role_state (class_id, member_role, state);

ALTER TABLE images
    ADD INDEX ix_images_owner_post_created (owner_id, post_id, created);
