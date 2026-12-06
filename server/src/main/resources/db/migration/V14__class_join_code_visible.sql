-- 入班码对管理员/超管直接可见：冗余存储明文码用于展示
-- 存量班级的明文码无法从哈希反推，统一生成新码并同步哈希（旧码一次性失效，新码可在后台直接查看）
ALTER TABLE school_class ADD COLUMN join_code VARCHAR(32) NULL AFTER class_code_hash;
UPDATE school_class SET join_code = UPPER(SUBSTRING(MD5(RAND()), 1, 8)) WHERE join_code IS NULL;
UPDATE school_class SET class_code_hash = SHA2(join_code, 256) WHERE join_code IS NOT NULL;
