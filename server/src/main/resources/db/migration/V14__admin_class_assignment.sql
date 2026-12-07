-- 管理员-班级多对多授权：一个管理员可管理多个班级，一个班级可有多个管理员
CREATE TABLE admin_class (
    admin_id CHAR(36) NOT NULL,
    class_id CHAR(36) NOT NULL,
    assigned_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (admin_id, class_id),
    CONSTRAINT fk_admin_class_admin FOREIGN KEY (admin_id) REFERENCES app_user(id),
    CONSTRAINT fk_admin_class_class FOREIGN KEY (class_id) REFERENCES school_class(id)
);

-- 存量普通管理员默认管理全部现有班级，保持迁移前的行为
INSERT INTO admin_class(admin_id, class_id)
SELECT a.id, c.id FROM app_user a CROSS JOIN school_class c WHERE a.role = 'ADMIN';
