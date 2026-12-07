-- Restore the two-tier administrator model: one seeded SUPER_ADMIN plus ordinary ADMINs
-- scoped to assigned classes (admin_class). Existing single ADMIN (the bootstrap account)
-- is promoted to SUPER_ADMIN, so an upgraded database keeps a working super admin.

ALTER TABLE app_user DROP KEY uq_user_admin;
ALTER TABLE app_user MODIFY COLUMN admin_slot TINYINT GENERATED ALWAYS AS (CASE WHEN role = 'SUPER_ADMIN' THEN 1 END) STORED;
ALTER TABLE app_user ADD UNIQUE KEY uq_user_super_admin (admin_slot);

ALTER TABLE app_user DROP CHECK ck_user_role;
ALTER TABLE app_user ADD CONSTRAINT ck_user_role CHECK (role IN ('SUPER_ADMIN', 'ADMIN', 'TEACHER', 'STUDENT'));

-- The single fixed display name for admins no longer applies; admins may choose display names.
ALTER TABLE app_user DROP CHECK ck_user_admin;
ALTER TABLE app_user ADD CONSTRAINT ck_user_admin CHECK (role NOT IN ('SUPER_ADMIN', 'ADMIN') OR status = 'ACTIVE');

UPDATE app_user SET role = 'SUPER_ADMIN' WHERE role = 'ADMIN';

CREATE TABLE admin_class (
    admin_id CHAR(36) NOT NULL,
    class_id CHAR(36) NOT NULL,
    assigned_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (admin_id, class_id),
    FOREIGN KEY (admin_id) REFERENCES app_user(id),
    FOREIGN KEY (class_id) REFERENCES school_class(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
