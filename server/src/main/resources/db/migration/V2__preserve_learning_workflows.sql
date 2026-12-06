-- Storage required by existing Web workflows; V1 remains the fresh schema baseline.
ALTER TABLE material ADD context_class_id CHAR(36),
    ADD FOREIGN KEY (context_class_id) REFERENCES school_class(id);
ALTER TABLE material_version ADD course_id CHAR(36),
    ADD FOREIGN KEY (course_id) REFERENCES course(id);
ALTER TABLE recitation ADD f3_flow VARCHAR(24),
    ADD CONSTRAINT ck_recitation_flow CHECK (f3_flow IS NULL OR f3_flow = 'F3_V02');
ALTER TABLE learning_tasks ADD parent_id CHAR(36), ADD course_id CHAR(36),
    ADD priority VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
    ADD source_kind VARCHAR(12), ADD source_id CHAR(36), ADD source_post CHAR(36),
    ADD UNIQUE KEY uq_task_source (owner_id, source_kind, source_id),
    ADD FOREIGN KEY (parent_id) REFERENCES learning_tasks(id) ON DELETE CASCADE,
    ADD FOREIGN KEY (course_id) REFERENCES library_courses(id),
    ADD FOREIGN KEY (source_post) REFERENCES posts(id),
    ADD CONSTRAINT ck_task_priority CHECK (priority IN ('HIGH','NORMAL','LOW'));
ALTER TABLE posts ADD course VARCHAR(80) NOT NULL DEFAULT '未分类';
ALTER TABLE studies ADD course_label VARCHAR(80) NOT NULL DEFAULT '';
ALTER TABLE notices DROP CHECK ck_notice_scope,
    ADD CONSTRAINT ck_notice_scope CHECK (
        (kind='ANNOUNCEMENT' AND class_id IS NOT NULL AND author_id IS NOT NULL AND recipient_id IS NULL AND post_id IS NULL AND comment_id IS NULL AND report_id IS NULL)
        OR (kind IN ('COMMENT','REPLY') AND recipient_id IS NOT NULL AND post_id IS NOT NULL AND comment_id IS NOT NULL AND report_id IS NULL)
        OR (kind='REPORT_RESULT' AND recipient_id IS NOT NULL AND report_id IS NOT NULL AND post_id IS NULL AND comment_id IS NULL)
    );
ALTER TABLE material ADD class_shared BOOLEAN NOT NULL DEFAULT FALSE;
