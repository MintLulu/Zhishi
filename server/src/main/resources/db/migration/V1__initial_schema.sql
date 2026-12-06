-- Fresh MySQL 8.0 schema for the redesigned application.
-- Account bootstrap runs in the service after Flyway. This file contains no credentials or demo data.

CREATE TABLE app_user (
    id CHAR(36) PRIMARY KEY,
    account_norm VARCHAR(254) COLLATE utf8mb4_0900_as_cs NOT NULL,
    display_name VARCHAR(80) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    admin_slot TINYINT GENERATED ALWAYS AS (CASE WHEN role = 'ADMIN' THEN 1 END) STORED,
    UNIQUE KEY uq_user_account (account_norm),
    UNIQUE KEY uq_user_admin (admin_slot),
    CONSTRAINT ck_user_role CHECK (role IN ('ADMIN', 'TEACHER', 'STUDENT')),
    CONSTRAINT ck_user_status CHECK (status IN ('ACTIVE', 'DISABLED', 'DELETED')),
    CONSTRAINT ck_user_admin CHECK (
        role <> 'ADMIN' OR (status = 'ACTIVE' AND BINARY display_name = BINARY '超级管理员')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE auth_session (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    access_digest CHAR(64) NOT NULL,
    refresh_digest CHAR(64) NOT NULL,
    access_expires TIMESTAMP(3) NOT NULL,
    refresh_expires TIMESTAMP(3) NOT NULL,
    revoked BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_session_access (access_digest),
    UNIQUE KEY uq_session_refresh (refresh_digest),
    KEY ix_session_user (user_id, revoked),
    KEY ix_session_refresh_expiry (refresh_expires),
    FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE school_class (
    id CHAR(36) PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    class_code VARCHAR(64) COLLATE utf8mb4_0900_as_ci NOT NULL,
    join_policy VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    likes_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    comments_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    bookmarks_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    reports_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    publish_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    student_api_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_class_code (class_code),
    CONSTRAINT ck_class_code CHECK (CHAR_LENGTH(TRIM(class_code)) > 0 AND class_code = TRIM(class_code)),
    CONSTRAINT ck_class_join_policy CHECK (join_policy IN ('OPEN', 'CLOSED')),
    CONSTRAINT ck_class_status CHECK (status IN ('ACTIVE', 'DISABLED', 'DELETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE class_membership (
    id CHAR(36) PRIMARY KEY,
    class_id CHAR(36) NOT NULL,
    user_id CHAR(36) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    join_source VARCHAR(16) NOT NULL,
    joined_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_membership (class_id, user_id),
    KEY ix_membership_class_state (class_id, state, user_id),
    KEY ix_membership_user_state (user_id, state, class_id),
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    CONSTRAINT ck_membership_state CHECK (state IN ('ACTIVE', 'REMOVED')),
    CONSTRAINT ck_membership_source CHECK (join_source IN ('CODE', 'ADMIN', 'IMPORT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE course (
    id CHAR(36) PRIMARY KEY,
    course_no VARCHAR(40) NOT NULL,
    name VARCHAR(120) NOT NULL,
    created_by CHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_course_no (course_no),
    FOREIGN KEY (created_by) REFERENCES app_user(id),
    CONSTRAINT ck_course_no CHECK (CHAR_LENGTH(TRIM(course_no)) > 0),
    CONSTRAINT ck_course_status CHECK (status IN ('ACTIVE', 'ARCHIVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE material (
    id CHAR(36) PRIMARY KEY,
    class_id CHAR(36),
    owner_id CHAR(36),
    created_by CHAR(36) NOT NULL,
    course_id CHAR(36) NOT NULL,
    title VARCHAR(160) NOT NULL,
    source_type VARCHAR(24) NOT NULL,
    visibility VARCHAR(12) NOT NULL,
    current_version_id CHAR(36),
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_material_class_id (class_id, id),
    KEY ix_material_class_course (class_id, state, course_id, created_at),
    KEY ix_material_owner (owner_id, state, created_at),
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (created_by) REFERENCES app_user(id),
    FOREIGN KEY (course_id) REFERENCES course(id),
    CONSTRAINT ck_material_scope CHECK (
        (class_id IS NOT NULL AND owner_id IS NULL AND source_type = 'TEACHER_CLASS' AND visibility = 'CLASS')
        OR (class_id IS NULL AND owner_id IS NOT NULL AND source_type = 'STUDENT_PERSONAL' AND visibility = 'PRIVATE')
    ),
    CONSTRAINT ck_material_title CHECK (CHAR_LENGTH(TRIM(title)) > 0),
    CONSTRAINT ck_material_state CHECK (state IN ('ACTIVE', 'ARCHIVED', 'DELETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE material_version (
    id CHAR(36) PRIMARY KEY,
    material_id CHAR(36) NOT NULL,
    version_no INT UNSIGNED NOT NULL,
    title VARCHAR(160) NOT NULL,
    source_file_key VARCHAR(512),
    extracted_text MEDIUMTEXT NOT NULL,
    checksum CHAR(64) NOT NULL,
    parse_mode VARCHAR(12) NOT NULL,
    parse_status VARCHAR(24) NOT NULL,
    created_by CHAR(36) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_material_version_no (material_id, version_no),
    UNIQUE KEY uq_material_version_id (material_id, id),
    FOREIGN KEY (material_id) REFERENCES material(id),
    FOREIGN KEY (created_by) REFERENCES app_user(id),
    CONSTRAINT ck_version_no CHECK (version_no > 0),
    CONSTRAINT ck_version_parse_mode CHECK (parse_mode IN ('AUTO', 'MANUAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE material ADD CONSTRAINT fk_material_current_version
    FOREIGN KEY (id, current_version_id) REFERENCES material_version(material_id, id);

CREATE TABLE knowledge_point (
    id CHAR(36) PRIMARY KEY,
    version_id CHAR(36) NOT NULL,
    point_text VARCHAR(500) NOT NULL,
    position_no INT UNSIGNED NOT NULL,
    origin VARCHAR(12) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_point_position (version_id, position_no),
    UNIQUE KEY uq_point_version_id (version_id, id),
    FOREIGN KEY (version_id) REFERENCES material_version(id),
    CONSTRAINT ck_point_origin CHECK (origin IN ('AUTO', 'MANUAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE student_keyword (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    term VARCHAR(120) NOT NULL,
    display_order INT UNSIGNED NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_keyword_term (user_id, version_id, term),
    UNIQUE KEY uq_keyword_order (user_id, version_id, display_order),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    FOREIGN KEY (version_id) REFERENCES material_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE class_assignments (
    id CHAR(36) PRIMARY KEY,
    class_id CHAR(36) NOT NULL,
    author_id CHAR(36) NOT NULL,
    material_id CHAR(36),
    title VARCHAR(140) NOT NULL,
    notes VARCHAR(1000) NOT NULL DEFAULT '',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    due_at DATETIME(3) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    KEY ix_assignment_class_due (class_id, state, due_at),
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    FOREIGN KEY (author_id) REFERENCES app_user(id),
    FOREIGN KEY (class_id, material_id) REFERENCES material(class_id, id),
    CONSTRAINT ck_assignment_state CHECK (state IN ('ACTIVE', 'WITHDRAWN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE learning_tasks (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    kind VARCHAR(16) NOT NULL DEFAULT 'PLAN',
    assignment_id CHAR(36),
    title VARCHAR(140),
    notes VARCHAR(1000),
    due_at DATETIME(3),
    exam_date DATE,
    completed_at TIMESTAMP(3),
    revision INT UNSIGNED NOT NULL DEFAULT 1,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_task_owner_assignment (owner_id, assignment_id),
    KEY ix_task_owner_due (owner_id, completed_at, due_at),
    KEY ix_task_owner_exam (owner_id, exam_date),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (assignment_id) REFERENCES class_assignments(id),
    CONSTRAINT ck_task_kind CHECK (
        (kind = 'PLAN' AND title IS NOT NULL AND assignment_id IS NULL AND exam_date IS NULL)
        OR (kind = 'EXAM' AND title IS NOT NULL AND assignment_id IS NULL AND exam_date IS NOT NULL AND due_at IS NULL)
        OR (kind = 'ASSIGNMENT' AND assignment_id IS NOT NULL AND title IS NULL AND notes IS NULL AND exam_date IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE reviews (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    knowledge_point_id CHAR(36) NOT NULL,
    rating VARCHAR(12) NOT NULL,
    due DATE NOT NULL,
    stage INT UNSIGNED NOT NULL DEFAULT 0,
    state VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    note VARCHAR(400) NOT NULL DEFAULT '',
    priority VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
    intervals JSON,
    UNIQUE KEY uq_review_owner_point (owner_id, knowledge_point_id),
    KEY ix_review_owner_due (owner_id, state, due),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (knowledge_point_id) REFERENCES knowledge_point(id),
    CONSTRAINT ck_review_rating CHECK (rating IN ('MASTERED', 'MISSED', 'UNSURE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE recitation (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    review_id CHAR(36),
    task_id CHAR(36),
    mode VARCHAR(16) NOT NULL,
    body MEDIUMTEXT NOT NULL,
    supplement_body MEDIUMTEXT,
    keyword_snapshot JSON,
    ai_result JSON,
    assessment_started BOOLEAN NOT NULL DEFAULT FALSE,
    challenge_sealed BOOLEAN NOT NULL DEFAULT FALSE,
    state VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    revision INT UNSIGNED NOT NULL DEFAULT 1,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    completed_at TIMESTAMP(3),
    UNIQUE KEY uq_recitation_version_id (version_id, id),
    UNIQUE KEY uq_recitation_user_id (user_id, id),
    KEY ix_recitation_version_latest (version_id, user_id, state, deleted, completed_at, id),
    KEY ix_recitation_owner_updated (user_id, deleted, updated_at),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    FOREIGN KEY (version_id) REFERENCES material_version(id),
    FOREIGN KEY (review_id) REFERENCES reviews(id),
    FOREIGN KEY (task_id) REFERENCES learning_tasks(id),
    CONSTRAINT ck_recitation_mode CHECK (mode IN ('HINT', 'CHALLENGE')),
    CONSTRAINT ck_recitation_state CHECK (
        (state = 'DRAFT' AND completed_at IS NULL)
        OR (state = 'COMPLETED' AND completed_at IS NOT NULL)
    ),
    CONSTRAINT ck_recitation_challenge CHECK (NOT challenge_sealed OR mode = 'CHALLENGE')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE self_assessment (
    recitation_id CHAR(36) NOT NULL,
    knowledge_point_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    rating VARCHAR(12) NOT NULL,
    assessed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (recitation_id, knowledge_point_id),
    FOREIGN KEY (version_id, recitation_id) REFERENCES recitation(version_id, id),
    FOREIGN KEY (version_id, knowledge_point_id) REFERENCES knowledge_point(version_id, id),
    CONSTRAINT ck_assessment_rating CHECK (rating IN ('MASTERED', 'MISSED', 'UNSURE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE recitation_followups (
    recitation_id CHAR(36) NOT NULL,
    prompt_key VARCHAR(40) NOT NULL,
    prompt TEXT NOT NULL,
    answer TEXT,
    PRIMARY KEY (recitation_id, prompt_key),
    FOREIGN KEY (recitation_id) REFERENCES recitation(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE review_history (
    id CHAR(36) PRIMARY KEY,
    review_id CHAR(36) NOT NULL,
    recitation_id CHAR(36),
    action VARCHAR(16) NOT NULL,
    rating VARCHAR(12),
    due DATE NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_review_history_recitation (review_id, recitation_id),
    KEY ix_review_history_time (review_id, created_at),
    FOREIGN KEY (review_id) REFERENCES reviews(id),
    FOREIGN KEY (recitation_id) REFERENCES recitation(id),
    CONSTRAINT ck_review_history_rating CHECK (rating IS NULL OR rating IN ('MASTERED', 'MISSED', 'UNSURE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE studies (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    material_id CHAR(36),
    task_id CHAR(36),
    mode VARCHAR(12) NOT NULL,
    timer_kind VARCHAR(12) NOT NULL DEFAULT 'COUNTDOWN',
    goal INT UNSIGNED NOT NULL,
    objective VARCHAR(160) NOT NULL DEFAULT '',
    state VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    confirmed_ms BIGINT UNSIGNED NOT NULL DEFAULT 0,
    last_ms BIGINT UNSIGNED NOT NULL,
    seq INT UNSIGNED NOT NULL DEFAULT 0,
    break_minutes SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    planned_rounds SMALLINT UNSIGNED NOT NULL DEFAULT 1,
    current_round SMALLINT UNSIGNED NOT NULL DEFAULT 1,
    break_until_ms BIGINT UNSIGNED NOT NULL DEFAULT 0,
    summary TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    ended_at TIMESTAMP(3),
    active_owner CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN state IN ('RUNNING', 'PAUSED', 'INTERRUPTED') THEN owner_id END
    ) STORED,
    UNIQUE KEY uq_active_study (active_owner),
    UNIQUE KEY uq_study_owner_id (owner_id, id),
    KEY ix_study_owner_history (owner_id, state, ended_at),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (material_id) REFERENCES material(id),
    FOREIGN KEY (task_id) REFERENCES learning_tasks(id),
    CONSTRAINT ck_study_mode CHECK (mode IN ('NORMAL', 'FOCUS')),
    CONSTRAINT ck_study_timer CHECK (timer_kind IN ('COUNTDOWN', 'STOPWATCH', 'POMODORO')),
    CONSTRAINT ck_study_state CHECK (
        (state IN ('RUNNING', 'PAUSED', 'INTERRUPTED') AND ended_at IS NULL)
        OR (state IN ('ENDED', 'DELETED') AND ended_at IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE study_events (
    study_id CHAR(36) NOT NULL,
    seq INT UNSIGNED NOT NULL,
    action VARCHAR(16) NOT NULL,
    millis INT UNSIGNED NOT NULL,
    reason VARCHAR(120),
    request_digest CHAR(64),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (study_id, seq),
    KEY ix_study_event_action (study_id, action, seq),
    FOREIGN KEY (study_id) REFERENCES studies(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE library_courses (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    title VARCHAR(80) NOT NULL,
    description VARCHAR(400) NOT NULL DEFAULT '',
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY ix_library_course_owner (owner_id, archived, created_at),
    FOREIGN KEY (owner_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE library_chapters (
    id CHAR(36) PRIMARY KEY,
    course_id CHAR(36) NOT NULL,
    title VARCHAR(120) NOT NULL,
    archived BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY ix_library_chapter_course (course_id, archived, created_at),
    FOREIGN KEY (course_id) REFERENCES library_courses(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE library_materials (
    chapter_id CHAR(36) NOT NULL,
    material_id CHAR(36) NOT NULL,
    source VARCHAR(16) NOT NULL DEFAULT 'LINKED',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (chapter_id, material_id),
    FOREIGN KEY (chapter_id) REFERENCES library_chapters(id) ON DELETE CASCADE,
    FOREIGN KEY (material_id) REFERENCES material(id),
    CONSTRAINT ck_library_material_source CHECK (source IN ('CREATED', 'LINKED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE library_imports (
    owner_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    chapter_id CHAR(36) NOT NULL,
    material_id CHAR(36) NOT NULL,
    PRIMARY KEY (owner_id, request_id),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (chapter_id) REFERENCES library_chapters(id) ON DELETE CASCADE,
    FOREIGN KEY (material_id) REFERENCES material(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE library_entries (
    id CHAR(36) PRIMARY KEY,
    chapter_id CHAR(36) NOT NULL,
    kind VARCHAR(8) NOT NULL,
    title VARCHAR(400) NOT NULL,
    body TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY ix_library_entry_chapter (chapter_id, kind, updated_at),
    FOREIGN KEY (chapter_id) REFERENCES library_chapters(id) ON DELETE CASCADE,
    CONSTRAINT ck_library_entry_kind CHECK (kind IN ('NOTE', 'CARD'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE learner_preferences (
    owner_id CHAR(36) PRIMARY KEY,
    theme VARCHAR(10) NOT NULL DEFAULT 'SYSTEM',
    font_size VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
    avatar VARCHAR(12) NOT NULL DEFAULT 'INITIAL',
    focus_goal SMALLINT UNSIGNED NOT NULL DEFAULT 25,
    review_goal SMALLINT UNSIGNED NOT NULL DEFAULT 3,
    reminders BOOLEAN NOT NULL DEFAULT TRUE,
    api_source_preference VARCHAR(8) NOT NULL DEFAULT 'PERSONAL',
    preferred_api_class_id CHAR(36),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (preferred_api_class_id) REFERENCES school_class(id),
    CONSTRAINT ck_preferred_api_source CHECK (api_source_preference IN ('PERSONAL', 'CLASS'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE posts (
    id CHAR(36) PRIMARY KEY,
    class_id CHAR(36) NOT NULL,
    owner_id CHAR(36) NOT NULL,
    recitation_id CHAR(36),
    study_id CHAR(36),
    text TEXT NOT NULL,
    tags JSON NOT NULL,
    result_card VARCHAR(120) NOT NULL DEFAULT '',
    visibility VARCHAR(12) NOT NULL DEFAULT 'PUBLIC',
    visibility_locked BOOLEAN NOT NULL DEFAULT FALSE,
    moderated_by CHAR(36),
    moderation_reason VARCHAR(500),
    state VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
    request_digest CHAR(64),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    active_recitation_id CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN state = 'ACTIVE' THEN recitation_id END
    ) STORED,
    active_study_id CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN state = 'ACTIVE' THEN study_id END
    ) STORED,
    UNIQUE KEY uq_post_active_recitation (active_recitation_id),
    UNIQUE KEY uq_post_active_study (active_study_id),
    KEY ix_post_class_feed (class_id, state, visibility, created_at),
    KEY ix_post_owner_feed (owner_id, class_id, state, created_at),
    KEY ix_post_recitation (recitation_id, visibility_locked, state),
    KEY ix_post_study (study_id, visibility_locked, state),
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (owner_id, recitation_id) REFERENCES recitation(user_id, id),
    FOREIGN KEY (owner_id, study_id) REFERENCES studies(owner_id, id),
    FOREIGN KEY (moderated_by) REFERENCES app_user(id),
    CONSTRAINT ck_post_source CHECK ((recitation_id IS NULL) <> (study_id IS NULL)),
    CONSTRAINT ck_post_visibility CHECK (visibility IN ('PUBLIC', 'PRIVATE')),
    CONSTRAINT ck_post_moderation CHECK (NOT visibility_locked OR (visibility = 'PRIVATE' AND moderated_by IS NOT NULL)),
    CONSTRAINT ck_post_state CHECK (state IN ('ACTIVE', 'DELETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE images (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    post_id CHAR(36),
    mime VARCHAR(20) NOT NULL,
    data MEDIUMBLOB NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY ix_image_owner_post_created (owner_id, post_id, created_at),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (post_id) REFERENCES posts(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE comments (
    id CHAR(36) PRIMARY KEY,
    post_id CHAR(36) NOT NULL,
    owner_id CHAR(36) NOT NULL,
    reply_to_id CHAR(36),
    text VARCHAR(1000) NOT NULL,
    visibility VARCHAR(12) NOT NULL DEFAULT 'PUBLIC',
    visibility_locked BOOLEAN NOT NULL DEFAULT FALSE,
    moderated_by CHAR(36),
    moderation_reason VARCHAR(500),
    state VARCHAR(12) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_comment_post_id (post_id, id),
    KEY ix_comments_post_feed (post_id, state, visibility, created_at),
    FOREIGN KEY (post_id) REFERENCES posts(id),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (post_id, reply_to_id) REFERENCES comments(post_id, id),
    FOREIGN KEY (moderated_by) REFERENCES app_user(id),
    CONSTRAINT ck_comment_visibility CHECK (visibility IN ('PUBLIC', 'PRIVATE')),
    CONSTRAINT ck_comment_moderation CHECK (NOT visibility_locked OR (visibility = 'PRIVATE' AND moderated_by IS NOT NULL)),
    CONSTRAINT ck_comment_state CHECK (state IN ('ACTIVE', 'DELETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE post_reactions (
    post_id CHAR(36) NOT NULL,
    kind VARCHAR(8) NOT NULL,
    user_id CHAR(36) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (post_id, kind, user_id),
    KEY ix_reaction_user_kind (user_id, kind, post_id),
    FOREIGN KEY (post_id) REFERENCES posts(id),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    CONSTRAINT ck_reaction_kind CHECK (kind IN ('LIKE', 'BOOKMARK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE post_reports (
    id CHAR(36) PRIMARY KEY,
    reporter_id CHAR(36) NOT NULL,
    publisher_id CHAR(36) NOT NULL,
    post_id CHAR(36) NOT NULL,
    comment_id CHAR(36),
    content_snapshot TEXT NOT NULL,
    target_created_at TIMESTAMP(3) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reason VARCHAR(500) NOT NULL,
    state VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    resolution_reason VARCHAR(500),
    resolved_by CHAR(36),
    resolved_at TIMESTAMP(3),
    target_id CHAR(36) GENERATED ALWAYS AS (COALESCE(comment_id, post_id)) STORED,
    target_kind VARCHAR(8) GENERATED ALWAYS AS (CASE WHEN comment_id IS NULL THEN 'POST' ELSE 'COMMENT' END) STORED,
    UNIQUE KEY uq_report_target (reporter_id, target_kind, target_id),
    KEY ix_report_post_state (post_id, state, created_at),
    FOREIGN KEY (reporter_id) REFERENCES app_user(id),
    FOREIGN KEY (publisher_id) REFERENCES app_user(id),
    FOREIGN KEY (post_id) REFERENCES posts(id),
    FOREIGN KEY (post_id, comment_id) REFERENCES comments(post_id, id),
    FOREIGN KEY (resolved_by) REFERENCES app_user(id),
    CONSTRAINT ck_report_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    CONSTRAINT ck_report_resolution CHECK (
        (state = 'PENDING' AND resolution_reason IS NULL AND resolved_by IS NULL AND resolved_at IS NULL)
        OR (state IN ('REJECTED', 'HIDDEN', 'DELETED') AND resolution_reason IS NOT NULL
            AND CHAR_LENGTH(TRIM(resolution_reason)) > 0 AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE notices (
    id CHAR(36) PRIMARY KEY,
    recipient_id CHAR(36),
    class_id CHAR(36),
    author_id CHAR(36),
    kind VARCHAR(16) NOT NULL,
    post_id CHAR(36),
    comment_id CHAR(36),
    report_id CHAR(36),
    title VARCHAR(140) NOT NULL,
    body TEXT NOT NULL,
    visible BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_notice_report_recipient (report_id, recipient_id),
    KEY ix_notice_class (class_id, kind, visible, created_at),
    KEY ix_notice_recipient (recipient_id, visible, created_at),
    FOREIGN KEY (recipient_id) REFERENCES app_user(id),
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    FOREIGN KEY (author_id) REFERENCES app_user(id),
    FOREIGN KEY (post_id) REFERENCES posts(id),
    FOREIGN KEY (post_id, comment_id) REFERENCES comments(post_id, id),
    FOREIGN KEY (report_id) REFERENCES post_reports(id),
    CONSTRAINT ck_notice_scope CHECK (
        (kind = 'ANNOUNCEMENT' AND class_id IS NOT NULL AND author_id IS NOT NULL
            AND recipient_id IS NULL AND post_id IS NULL AND comment_id IS NULL AND report_id IS NULL)
        OR (kind = 'COMMENT' AND recipient_id IS NOT NULL AND post_id IS NOT NULL
            AND comment_id IS NOT NULL AND report_id IS NULL)
        OR (kind = 'REPORT_RESULT' AND recipient_id IS NOT NULL AND report_id IS NOT NULL
            AND post_id IS NULL AND comment_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE notice_reads (
    user_id CHAR(36) NOT NULL,
    notice_id CHAR(36) NOT NULL,
    read_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id, notice_id),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    FOREIGN KEY (notice_id) REFERENCES notices(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE audit (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    actor_id CHAR(36) NOT NULL,
    class_id CHAR(36),
    action VARCHAR(48) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    target_type VARCHAR(32),
    target_id CHAR(36),
    result VARCHAR(12) NOT NULL,
    detail JSON,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY ix_audit_time (created_at, id),
    KEY ix_audit_action_time (action, created_at),
    KEY ix_audit_actor_time (actor_id, created_at),
    KEY ix_audit_class_time (class_id, created_at),
    FOREIGN KEY (actor_id) REFERENCES app_user(id),
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    CONSTRAINT ck_audit_result CHECK (result IN ('SUCCESS', 'FAILED', 'DENIED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE student_ai_settings (
    user_id CHAR(36) PRIMARY KEY,
    protocol VARCHAR(40) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    model VARCHAR(200) NOT NULL,
    key_ciphertext VARBINARY(4096) NOT NULL,
    FOREIGN KEY (user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE class_ai_settings (
    class_id CHAR(36) PRIMARY KEY,
    provider_user_id CHAR(36) NOT NULL,
    protocol VARCHAR(40) NOT NULL,
    endpoint VARCHAR(2048) NOT NULL,
    model VARCHAR(200) NOT NULL,
    key_ciphertext VARBINARY(4096) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    generation CHAR(36) NOT NULL,
    FOREIGN KEY (class_id) REFERENCES school_class(id),
    FOREIGN KEY (provider_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ai_settings_transport (
    actor_id CHAR(36) NOT NULL,
    target VARCHAR(48) NOT NULL,
    kid CHAR(36) NOT NULL,
    private_ciphertext VARBINARY(4096) NOT NULL,
    expires_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (actor_id, target),
    KEY ix_ai_transport_expiry (expires_at),
    FOREIGN KEY (actor_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ai_byok_master_binding (
    id TINYINT UNSIGNED PRIMARY KEY,
    fingerprint BINARY(32),
    CONSTRAINT ck_ai_master_singleton CHECK (id = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Empty registry slot for the encryption subsystem. It contains no key or fingerprint.
INSERT INTO ai_byok_master_binding (id, fingerprint) VALUES (1, NULL);
