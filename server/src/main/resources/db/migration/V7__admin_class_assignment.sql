-- Two-tier administration on the original role set (队长模型):
-- ADMIN = super admin (unique, enforced by uq_user_admin in V1), TEACHER = ordinary admin.
-- Ordinary admins are scoped to assigned classes via the admin_class many-to-many table.
CREATE TABLE admin_class (
    admin_id CHAR(36) NOT NULL,
    class_id CHAR(36) NOT NULL,
    assigned_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (admin_id, class_id),
    FOREIGN KEY (admin_id) REFERENCES app_user(id),
    FOREIGN KEY (class_id) REFERENCES school_class(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
