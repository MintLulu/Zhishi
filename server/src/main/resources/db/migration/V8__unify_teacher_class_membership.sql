-- Unify teacher-class assignments into class_membership as the single source of truth.
-- Preserves V1..V7 history and backfills any rows created in admin_class by V7.
INSERT INTO class_membership (id, class_id, user_id, state, join_source, joined_at)
SELECT UUID(), ac.class_id, ac.admin_id, 'ACTIVE', 'ADMIN', ac.assigned_at
FROM admin_class ac
JOIN app_user u ON u.id = ac.admin_id AND u.role = 'TEACHER' AND u.status <> 'DELETED'
JOIN school_class c ON c.id = ac.class_id AND c.status <> 'DELETED'
ON DUPLICATE KEY UPDATE
    state = 'ACTIVE',
    join_source = 'ADMIN';
