ALTER TABLE school_class
    ADD COLUMN daily_ai_limit INT DEFAULT NULL,
    ADD CONSTRAINT ck_class_daily_ai_limit CHECK (daily_ai_limit BETWEEN 1 AND 10000);

CREATE TABLE class_ai_daily_usage (
    class_id CHAR(36) NOT NULL,
    usage_date DATE NOT NULL,
    student_id CHAR(36) NOT NULL,
    calls BIGINT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (class_id, usage_date, student_id),
    FOREIGN KEY (class_id) REFERENCES school_class(id) ON DELETE CASCADE,
    FOREIGN KEY (student_id) REFERENCES app_user(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
