-- F3 iteration 3: course-level exam preparation dialogue and AI mastery assessment.
-- Snapshots keep the course/material/point text at start so later edits do not change a running session.
CREATE TABLE exam_session (
    id CHAR(36) PRIMARY KEY,
    user_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    course_id CHAR(36) NOT NULL,
    course_title VARCHAR(200) NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'IN_PROGRESS',
    point_count INT NOT NULL,
    truncated BOOLEAN NOT NULL DEFAULT FALSE,
    current_seq INT,
    revision INT UNSIGNED NOT NULL DEFAULT 1,
    ai_source JSON,
    failure VARCHAR(200),
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    ended_at TIMESTAMP(3),
    completed_at TIMESTAMP(3),
    UNIQUE KEY uq_exam_session_request (user_id, request_id),
    KEY ix_exam_session_owner (user_id, deleted, updated_at),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    CONSTRAINT ck_exam_session_state CHECK (state IN ('IN_PROGRESS','ENDED','EVALUATING','COMPLETED','FAILED')),
    CONSTRAINT ck_exam_session_points CHECK (point_count BETWEEN 1 AND 80),
    CONSTRAINT ck_exam_session_completed CHECK ((state = 'COMPLETED') = (completed_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE exam_session_point (
    session_id CHAR(36) NOT NULL,
    seq INT NOT NULL,
    knowledge_point_id CHAR(36) NOT NULL,
    version_id CHAR(36) NOT NULL,
    material_title VARCHAR(200) NOT NULL,
    point_text VARCHAR(500) NOT NULL,
    sources JSON NOT NULL,
    state VARCHAR(12) NOT NULL DEFAULT 'PENDING',
    ai_result VARCHAR(12),
    ai_reason VARCHAR(600),
    ai_confidence VARCHAR(8),
    ai_evidence JSON,
    final_result VARCHAR(12),
    PRIMARY KEY (session_id, seq),
    UNIQUE KEY uq_exam_point (session_id, knowledge_point_id),
    FOREIGN KEY (session_id) REFERENCES exam_session(id) ON DELETE CASCADE,
    CONSTRAINT ck_exam_point_state CHECK (state IN ('PENDING','ASKED','ANSWERED','SKIPPED')),
    CONSTRAINT ck_exam_point_ai CHECK (ai_result IS NULL OR ai_result IN ('MASTERED','UNSURE','MISSED')),
    CONSTRAINT ck_exam_point_confidence CHECK (ai_confidence IS NULL OR ai_confidence IN ('HIGH','MEDIUM','LOW')),
    CONSTRAINT ck_exam_point_final CHECK (final_result IS NULL OR final_result IN ('MASTERED','UNSURE','MISSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE exam_message (
    session_id CHAR(36) NOT NULL,
    seq INT NOT NULL,
    role VARCHAR(8) NOT NULL,
    kind VARCHAR(12) NOT NULL,
    point_seq INT,
    content TEXT NOT NULL,
    ai_generated BOOLEAN NOT NULL DEFAULT FALSE,
    request_id CHAR(36),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (session_id, seq),
    UNIQUE KEY uq_exam_message_request (session_id, request_id),
    FOREIGN KEY (session_id) REFERENCES exam_session(id) ON DELETE CASCADE,
    CONSTRAINT ck_exam_message_role CHECK (role IN ('TUTOR','STUDENT','SYSTEM')),
    CONSTRAINT ck_exam_message_kind CHECK (kind IN ('QUESTION','ANSWER','CLARIFY','HINT','SKIP','REPLY','END'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE recitation
    ADD exam_session_id CHAR(36),
    DROP CHECK ck_recitation_mode;
ALTER TABLE recitation
    ADD CONSTRAINT ck_recitation_mode CHECK (mode IN ('HINT', 'CHALLENGE', 'EXAM')),
    ADD CONSTRAINT ck_recitation_exam CHECK ((mode = 'EXAM') = (exam_session_id IS NOT NULL)),
    ADD CONSTRAINT fk_recitation_exam FOREIGN KEY (exam_session_id) REFERENCES exam_session(id);
