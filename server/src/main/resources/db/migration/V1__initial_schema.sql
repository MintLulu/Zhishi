CREATE TABLE app_user (
    id CHAR(36) PRIMARY KEY,
    account_norm VARCHAR(254) NOT NULL UNIQUE,
    display_name VARCHAR(80) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT ck_app_user_role CHECK (role IN ('STUDENT', 'TEACHER', 'ADMIN'))
);

CREATE TABLE school_class (
    id CHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    class_code_hash CHAR(64) NOT NULL UNIQUE,
    join_policy VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE TABLE class_membership (
    id CHAR(36) PRIMARY KEY,
    class_id CHAR(36),
    user_id CHAR(36) NOT NULL,
    member_role VARCHAR(16) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    join_source VARCHAR(16) NOT NULL,
    joined_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_membership_class FOREIGN KEY (class_id) REFERENCES school_class(id),
    CONSTRAINT fk_membership_user FOREIGN KEY (user_id) REFERENCES app_user(id),
    CONSTRAINT uq_membership UNIQUE (class_id, user_id)
);

CREATE TABLE material (
    id CHAR(36) PRIMARY KEY,
    uploader_id CHAR(36) NOT NULL,
    class_id CHAR(36) NOT NULL,
    source_type VARCHAR(24) NOT NULL,
    visibility VARCHAR(24) NOT NULL,
    current_version_id CHAR(36),
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_material_uploader FOREIGN KEY (uploader_id) REFERENCES app_user(id),
    CONSTRAINT fk_material_class FOREIGN KEY (class_id) REFERENCES school_class(id),
    CONSTRAINT ck_material_source CHECK (source_type IN ('STUDENT_PERSONAL', 'TEACHER_CLASS')),
    CONSTRAINT ck_material_visibility CHECK (visibility IN ('OWNER_AND_TEACHERS', 'CLASS')),
    CONSTRAINT ck_material_class_scope CHECK (source_type <> 'TEACHER_CLASS' OR class_id IS NOT NULL),
    CONSTRAINT ck_student_class_visibility CHECK (visibility <> 'CLASS' OR class_id IS NOT NULL)
);

CREATE TABLE material_version (
    id CHAR(36) PRIMARY KEY,
    material_id CHAR(36) NOT NULL,
    version_no INT NOT NULL,
    title VARCHAR(160) NOT NULL,
    source_file_key VARCHAR(512),
    extracted_text MEDIUMTEXT NOT NULL,
    checksum CHAR(64) NOT NULL,
    parse_mode VARCHAR(12) NOT NULL,
    parse_status VARCHAR(24) NOT NULL,
    created_by CHAR(36) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_version_material FOREIGN KEY (material_id) REFERENCES material(id),
    CONSTRAINT fk_version_creator FOREIGN KEY (created_by) REFERENCES app_user(id),
    CONSTRAINT uq_material_version UNIQUE (material_id, version_no),
    CONSTRAINT ck_parse_mode CHECK (parse_mode IN ('AUTO', 'MANUAL'))
);

ALTER TABLE material ADD CONSTRAINT fk_material_current_version
    FOREIGN KEY (current_version_id) REFERENCES material_version(id);

CREATE TABLE knowledge_point (
    id CHAR(36) PRIMARY KEY,
    version_id CHAR(36) NOT NULL,
    point_text VARCHAR(500) NOT NULL,
    position_no INT NOT NULL,
    origin VARCHAR(12) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_point_version FOREIGN KEY (version_id) REFERENCES material_version(id),
    CONSTRAINT uq_point_position UNIQUE (version_id, position_no),
    CONSTRAINT ck_point_origin CHECK (origin IN ('AUTO', 'MANUAL'))
);

CREATE TABLE student_keyword (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    term VARCHAR(120) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_keyword_user FOREIGN KEY (user_id) REFERENCES app_user(id),
    CONSTRAINT fk_keyword_version FOREIGN KEY (version_id) REFERENCES material_version(id),
    CONSTRAINT uq_user_version_term UNIQUE (user_id, version_id, term)
);

CREATE TABLE recitation (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    mode VARCHAR(16) NOT NULL,
    body MEDIUMTEXT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    revision INT NOT NULL DEFAULT 1,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    completed_at TIMESTAMP(3),
    CONSTRAINT fk_recitation_user FOREIGN KEY (user_id) REFERENCES app_user(id),
    CONSTRAINT fk_recitation_version FOREIGN KEY (version_id) REFERENCES material_version(id),
    CONSTRAINT ck_recitation_mode CHECK (mode IN ('HINT', 'CHALLENGE')),
    CONSTRAINT ck_recitation_state CHECK (state IN ('DRAFT', 'COMPLETED'))
);

CREATE TABLE self_assessment (
    id CHAR(36) PRIMARY KEY,
    recitation_id CHAR(36) NOT NULL,
    knowledge_point_id CHAR(36) NOT NULL,
    result VARCHAR(16) NOT NULL,
    assessed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_assessment_recitation FOREIGN KEY (recitation_id) REFERENCES recitation(id),
    CONSTRAINT fk_assessment_point FOREIGN KEY (knowledge_point_id) REFERENCES knowledge_point(id),
    CONSTRAINT uq_recitation_point UNIQUE (recitation_id, knowledge_point_id),
    CONSTRAINT ck_assessment_result CHECK (result IN ('MASTERED', 'MISSED', 'UNSURE'))
);

CREATE INDEX ix_membership_user ON class_membership(user_id, state);
CREATE INDEX ix_material_class_visibility ON material(class_id, visibility, state);
CREATE INDEX ix_recitation_owner_updated ON recitation(user_id, updated_at);
