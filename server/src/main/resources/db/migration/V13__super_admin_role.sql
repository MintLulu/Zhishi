-- 超级管理员：新增 SUPER_ADMIN 角色，最早创建的管理员自动升级为超管
ALTER TABLE app_user DROP CHECK ck_app_user_role;
ALTER TABLE app_user ADD CONSTRAINT ck_app_user_role CHECK (role IN ('STUDENT', 'TEACHER', 'ADMIN', 'SUPER_ADMIN'));
UPDATE app_user SET role = 'SUPER_ADMIN' WHERE role = 'ADMIN' ORDER BY created_at ASC, id ASC LIMIT 1;
