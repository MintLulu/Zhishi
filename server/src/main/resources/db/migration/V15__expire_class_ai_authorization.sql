-- The role split in V13 makes only SUPER_ADMIN the singleton account with a fixed name.
-- Older dev versions allowed that account to edit its display name.
UPDATE app_user SET display_name='超级管理员' WHERE role='SUPER_ADMIN' AND BINARY display_name<>BINARY '超级管理员';
ALTER TABLE app_user DROP CHECK ck_user_admin,
    MODIFY admin_slot TINYINT GENERATED ALWAYS AS (CASE WHEN role='SUPER_ADMIN' THEN 1 END) STORED,
    ADD CONSTRAINT ck_super_admin CHECK (
        role<>'SUPER_ADMIN' OR (status='ACTIVE' AND BINARY display_name=BINARY '超级管理员')
    );

-- Certificates of the account and membership state under which the teacher saved a key.
-- Losing either active state clears its reference in the same transaction. Restoring
-- a user or rejoining a class cannot recreate it; saving a new configuration can.
ALTER TABLE app_user ADD UNIQUE KEY uq_ai_provider_state (id, status, role);
ALTER TABLE class_membership ADD UNIQUE KEY uq_ai_member_state (id, state);
ALTER TABLE class_ai_settings
    ADD grant_user_id CHAR(36) NULL,
    ADD grant_user_status VARCHAR(16) NULL,
    ADD grant_role VARCHAR(16) NULL,
    ADD grant_member_id CHAR(36) NULL,
    ADD grant_member_state VARCHAR(16) NULL,
    ADD grant_admin_id CHAR(36) NULL,
    ADD grant_admin_class_id CHAR(36) NULL,
    ADD CONSTRAINT fk_class_ai_provider_grant FOREIGN KEY (grant_user_id, grant_user_status, grant_role)
        REFERENCES app_user(id, status, role) ON UPDATE SET NULL ON DELETE SET NULL,
    ADD CONSTRAINT fk_class_ai_member_grant FOREIGN KEY (grant_member_id, grant_member_state)
        REFERENCES class_membership(id, state) ON UPDATE SET NULL ON DELETE SET NULL,
    ADD CONSTRAINT fk_class_ai_admin_grant FOREIGN KEY (grant_admin_id, grant_admin_class_id)
        REFERENCES admin_class(admin_id, class_id) ON UPDATE SET NULL ON DELETE SET NULL;

UPDATE class_ai_settings s
JOIN app_user u ON u.id=s.provider_user_id AND u.status='ACTIVE'
LEFT JOIN class_membership m ON u.role='TEACHER' AND m.class_id=s.class_id
    AND m.user_id=u.id AND m.state='ACTIVE'
LEFT JOIN admin_class ac ON u.role='ADMIN' AND ac.class_id=s.class_id AND ac.admin_id=u.id
SET s.grant_user_id=u.id, s.grant_user_status=u.status, s.grant_role=u.role,
    s.grant_member_id=m.id, s.grant_member_state=m.state,
    s.grant_admin_id=ac.admin_id, s.grant_admin_class_id=ac.class_id
WHERE u.role='SUPER_ADMIN' OR ac.admin_id IS NOT NULL OR m.id IS NOT NULL;
