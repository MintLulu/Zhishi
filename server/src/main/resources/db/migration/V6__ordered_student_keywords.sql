ALTER TABLE student_keyword
    ADD COLUMN display_order INT NULL,
    ADD CONSTRAINT ck_student_keyword_display_order CHECK (display_order IS NULL OR display_order >= 0),
    ADD CONSTRAINT uq_student_keyword_display_order UNIQUE (user_id, version_id, display_order);
