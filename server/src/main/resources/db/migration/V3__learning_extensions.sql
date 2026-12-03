-- Extend the formal learning model and keep one copy of each learning record.
ALTER TABLE material_version
    ADD COLUMN course VARCHAR(80) NOT NULL DEFAULT '未分类';

ALTER TABLE recitation
    ADD COLUMN keyword_snapshot JSON,
    ADD COLUMN assessment_started BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN deleted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN review_id CHAR(36),
    ADD COLUMN task_id CHAR(36),
    ADD INDEX ix_recitation_review_draft (review_id, user_id, deleted, state, assessment_started, updated_at),
    ADD INDEX ix_recitation_growth (user_id, version_id, deleted, state, updated_at),
    ADD INDEX ix_recitation_owner_state_activity (user_id, deleted, state, updated_at),
    ADD INDEX ix_recitation_task (user_id, task_id, updated_at);

CREATE TABLE reviews (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    point_idx INT NOT NULL,
    rating VARCHAR(12) NOT NULL,
    due DATE NOT NULL,
    stage INT NOT NULL DEFAULT 0,
    state VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    note VARCHAR(400) NOT NULL DEFAULT '',
    priority VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
    intervals JSON,
    UNIQUE (owner_id, version_id, point_idx),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    FOREIGN KEY (version_id) REFERENCES material_version(id),
    INDEX (owner_id, state, due)
);

ALTER TABLE recitation
    ADD CONSTRAINT fk_recitation_review FOREIGN KEY (review_id) REFERENCES reviews(id);

CREATE TABLE review_history (
    id CHAR(36) PRIMARY KEY,
    review_id CHAR(36) NOT NULL,
    recitation_id CHAR(36),
    action VARCHAR(12) NOT NULL,
    rating VARCHAR(12),
    due DATE NOT NULL,
    created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (review_id) REFERENCES reviews(id),
    FOREIGN KEY (recitation_id) REFERENCES recitation(id),
    UNIQUE (review_id, recitation_id),
    INDEX (review_id, created)
);

CREATE TABLE studies (
    id CHAR(36) PRIMARY KEY,
    owner_id CHAR(36) NOT NULL,
    mode VARCHAR(12) NOT NULL,
    goal INT NOT NULL,
    state VARCHAR(12) NOT NULL DEFAULT 'RUNNING',
    active_owner CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN state IN ('RUNNING', 'PAUSED', 'INTERRUPTED') THEN owner_id END
    ) STORED,
    confirmed_ms BIGINT NOT NULL DEFAULT 0,
    last_ms BIGINT NOT NULL,
    seq INT NOT NULL DEFAULT 0,
    summary TEXT NOT NULL,
    created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    ended_at TIMESTAMP(3),
    timer_kind VARCHAR(12) NOT NULL DEFAULT 'COUNTDOWN',
    course_label VARCHAR(80) NOT NULL DEFAULT '',
    objective VARCHAR(160) NOT NULL DEFAULT '',
    break_minutes SMALLINT NOT NULL DEFAULT 0,
    planned_rounds SMALLINT NOT NULL DEFAULT 1,
    current_round SMALLINT NOT NULL DEFAULT 1,
    break_until_ms BIGINT NOT NULL DEFAULT 0,
    task_id CHAR(36),
    FOREIGN KEY (owner_id) REFERENCES app_user(id),
    UNIQUE (active_owner),
    INDEX (owner_id, updated),
    INDEX ix_studies_owner_end (owner_id, state, ended_at),
    INDEX ix_study_task (owner_id, task_id, updated)
);

CREATE TABLE study_events (
    study_id CHAR(36) NOT NULL,
    seq INT NOT NULL,
    action VARCHAR(16) NOT NULL,
    millis INT NOT NULL,
    reason VARCHAR(120),
    created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    request_digest CHAR(64),
    PRIMARY KEY (study_id, seq),
    FOREIGN KEY (study_id) REFERENCES studies(id),
    INDEX ix_study_events_session_created (study_id, created),
    INDEX ix_study_event_action (study_id, action, seq)
);

CREATE TABLE library_courses (
 id CHAR(36) PRIMARY KEY, owner_id CHAR(36) NOT NULL, title VARCHAR(80) NOT NULL,
 description VARCHAR(400) NOT NULL DEFAULT '', archived BOOLEAN NOT NULL DEFAULT FALSE,
 created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(owner_id) REFERENCES app_user(id), INDEX(owner_id, archived, created)
);
CREATE TABLE library_chapters (
 id CHAR(36) PRIMARY KEY, course_id CHAR(36) NOT NULL, title VARCHAR(120) NOT NULL,
 archived BOOLEAN NOT NULL DEFAULT FALSE, created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(course_id) REFERENCES library_courses(id), INDEX(course_id, archived, created)
);
CREATE TABLE library_materials (
 chapter_id CHAR(36) NOT NULL, material_id CHAR(36) NOT NULL,
 source VARCHAR(120) NOT NULL DEFAULT '', created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(chapter_id, material_id),
 FOREIGN KEY(chapter_id) REFERENCES library_chapters(id),
 FOREIGN KEY(material_id) REFERENCES material(id)
);
CREATE TABLE library_imports (
 owner_id CHAR(36) NOT NULL, request_id CHAR(36) NOT NULL, chapter_id CHAR(36) NOT NULL, material_id CHAR(36) NOT NULL,
 PRIMARY KEY(owner_id, request_id),
 FOREIGN KEY(owner_id) REFERENCES app_user(id),
 FOREIGN KEY(chapter_id) REFERENCES library_chapters(id),
 FOREIGN KEY(material_id) REFERENCES material(id)
);
CREATE TABLE library_notes (
 id CHAR(36) PRIMARY KEY, chapter_id CHAR(36) NOT NULL, title VARCHAR(120) NOT NULL, body TEXT NOT NULL,
 updated TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 FOREIGN KEY(chapter_id) REFERENCES library_chapters(id), INDEX(chapter_id, updated)
);
CREATE TABLE library_cards (
 id CHAR(36) PRIMARY KEY, chapter_id CHAR(36) NOT NULL, question VARCHAR(400) NOT NULL, answer TEXT NOT NULL,
 updated TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 FOREIGN KEY(chapter_id) REFERENCES library_chapters(id), INDEX(chapter_id, updated)
);
CREATE TABLE recitation_followups (
 recitation_id CHAR(36) NOT NULL, prompt_key VARCHAR(10) NOT NULL, answer TEXT NOT NULL,
 PRIMARY KEY(recitation_id,prompt_key),
 FOREIGN KEY(recitation_id) REFERENCES recitation(id)
);

CREATE TABLE learner_preferences (
 owner_id CHAR(36) PRIMARY KEY,
 theme VARCHAR(10) NOT NULL DEFAULT 'SYSTEM',
 font_size VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
 avatar VARCHAR(12) NOT NULL DEFAULT 'INITIAL',
 focus_goal SMALLINT NOT NULL DEFAULT 25,
 review_goal SMALLINT NOT NULL DEFAULT 3,
 reminders BOOLEAN NOT NULL DEFAULT TRUE,
 FOREIGN KEY(owner_id) REFERENCES app_user(id)
);
CREATE TABLE learning_tasks (
 id CHAR(36) PRIMARY KEY, owner_id CHAR(36) NOT NULL,
 parent_id CHAR(36), course_id CHAR(36), source_kind VARCHAR(12), source_id CHAR(36), source_post CHAR(36),
 title VARCHAR(140) NOT NULL, notes VARCHAR(1000) NOT NULL,
 kind VARCHAR(12) NOT NULL DEFAULT 'TASK', priority VARCHAR(12) NOT NULL DEFAULT 'NORMAL', due DATE,
 completed_at TIMESTAMP(3), revision INT NOT NULL DEFAULT 1,
 created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(owner_id) REFERENCES app_user(id),
 FOREIGN KEY(parent_id) REFERENCES learning_tasks(id) ON DELETE CASCADE,
 FOREIGN KEY(course_id) REFERENCES library_courses(id) ON DELETE SET NULL,
 UNIQUE(owner_id,source_kind,source_id), INDEX(owner_id,due,completed_at)
);

ALTER TABLE recitation
    ADD CONSTRAINT fk_recitation_task FOREIGN KEY (task_id) REFERENCES learning_tasks(id) ON DELETE SET NULL;

ALTER TABLE studies
    ADD CONSTRAINT fk_study_task FOREIGN KEY (task_id) REFERENCES learning_tasks(id) ON DELETE SET NULL;
