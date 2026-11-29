CREATE TABLE posts (
 id CHAR(36) PRIMARY KEY, owner_id CHAR(36) NOT NULL, cohort CHAR(36) NOT NULL,
 kind VARCHAR(12) NOT NULL, record_id CHAR(36) NOT NULL, text TEXT NOT NULL, tags JSON NOT NULL,
 state VARCHAR(12) NOT NULL DEFAULT 'VISIBLE', request_digest CHAR(64),
 created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(owner_id) REFERENCES app_user(id), FOREIGN KEY(cohort) REFERENCES school_class(id), INDEX(cohort, state, created), INDEX(owner_id, kind, record_id, state)
);
CREATE TABLE images (
 id CHAR(36) PRIMARY KEY, owner_id CHAR(36) NOT NULL, post_id CHAR(36), mime VARCHAR(20) NOT NULL, data MEDIUMBLOB NOT NULL,
 created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(owner_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES posts(id)
);
CREATE TABLE comments (
 id CHAR(36) PRIMARY KEY, post_id CHAR(36) NOT NULL, owner_id CHAR(36) NOT NULL,
 text VARCHAR(1000) NOT NULL, state VARCHAR(12) NOT NULL DEFAULT 'VISIBLE',
 created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(post_id) REFERENCES posts(id), FOREIGN KEY(owner_id) REFERENCES app_user(id), INDEX(post_id, created)
);

ALTER TABLE posts
  ADD COLUMN course VARCHAR(80) COLLATE utf8mb4_0900_as_cs NOT NULL DEFAULT '未分类',
  ADD COLUMN result_card VARCHAR(120) NOT NULL DEFAULT '',
  ADD INDEX ix_posts_course_feed (cohort,course,state,created);

ALTER TABLE comments
  ADD COLUMN reply_to_id CHAR(36),
  ADD CONSTRAINT fk_comment_reply FOREIGN KEY (reply_to_id) REFERENCES comments(id);

CREATE TABLE post_likes (
  post_id CHAR(36) NOT NULL,
  account_id CHAR(36) NOT NULL,
  PRIMARY KEY(post_id,account_id),
  FOREIGN KEY(post_id) REFERENCES posts(id),
  FOREIGN KEY(account_id) REFERENCES app_user(id)
);

CREATE TABLE post_bookmarks (
  post_id CHAR(36) NOT NULL,
  account_id CHAR(36) NOT NULL,
  PRIMARY KEY(post_id,account_id),
  FOREIGN KEY(post_id) REFERENCES posts(id),
  FOREIGN KEY(account_id) REFERENCES app_user(id)
);

CREATE TABLE post_reports (
  id CHAR(36) PRIMARY KEY,
  reporter_id CHAR(36) NOT NULL,
  post_id CHAR(36) NOT NULL,
  comment_id CHAR(36),
  target_id CHAR(36) GENERATED ALWAYS AS (COALESCE(comment_id,post_id)) STORED,
  target_kind VARCHAR(12) GENERATED ALWAYS AS (CASE WHEN comment_id IS NULL THEN 'POST' ELSE 'COMMENT' END) STORED,
  reason VARCHAR(500) NOT NULL,
  state VARCHAR(12) NOT NULL DEFAULT 'OPEN',
  resolution VARCHAR(500),
  created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  resolved_at TIMESTAMP(3) NULL,
  FOREIGN KEY(reporter_id) REFERENCES app_user(id),
  FOREIGN KEY(post_id) REFERENCES posts(id),
  FOREIGN KEY(comment_id) REFERENCES comments(id),
  UNIQUE(reporter_id,target_kind,target_id),
  INDEX(post_id,state,created)
);

CREATE TABLE class_announcements (
  id CHAR(36) PRIMARY KEY,
  cohort CHAR(36) NOT NULL,
  author_id CHAR(36) NOT NULL,
  title VARCHAR(100) NOT NULL,
  body VARCHAR(2000) NOT NULL,
  visible BOOLEAN NOT NULL DEFAULT TRUE,
  created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  FOREIGN KEY(author_id) REFERENCES app_user(id),
  FOREIGN KEY(cohort) REFERENCES school_class(id),
  INDEX(cohort,visible,created)
);

CREATE TABLE social_notices (
  id CHAR(36) PRIMARY KEY,
  account_id CHAR(36) NOT NULL,
  kind VARCHAR(16) NOT NULL,
  post_id CHAR(36),
  comment_id CHAR(36),
  report_id CHAR(36),
  created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  FOREIGN KEY(account_id) REFERENCES app_user(id),
  FOREIGN KEY(post_id) REFERENCES posts(id),
  FOREIGN KEY(comment_id) REFERENCES comments(id),
  FOREIGN KEY(report_id) REFERENCES post_reports(id),
  INDEX(account_id,created)
);

CREATE TABLE notice_reads (
  account_id CHAR(36) NOT NULL,
  notice_id CHAR(36) NOT NULL,
  PRIMARY KEY(account_id,notice_id),
  FOREIGN KEY(account_id) REFERENCES app_user(id)
);

CREATE TABLE class_social_settings (
  cohort CHAR(36) PRIMARY KEY,
  likes_enabled BOOLEAN NOT NULL DEFAULT TRUE,
  comments_enabled BOOLEAN NOT NULL DEFAULT TRUE,
  reports_enabled BOOLEAN NOT NULL DEFAULT TRUE,
  FOREIGN KEY(cohort) REFERENCES school_class(id)
);

CREATE TABLE class_assignments (
 id CHAR(36) PRIMARY KEY, cohort CHAR(36) NOT NULL, author_id CHAR(36) NOT NULL,
 title VARCHAR(140) NOT NULL, notes VARCHAR(1000) NOT NULL, due DATE NOT NULL,
 material_id CHAR(36), state VARCHAR(12) NOT NULL DEFAULT 'VISIBLE',
 created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(author_id) REFERENCES app_user(id), FOREIGN KEY(cohort) REFERENCES school_class(id),
 FOREIGN KEY(material_id) REFERENCES material(id),
 INDEX(cohort,state,due)
);

CREATE TABLE audit (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_id CHAR(36) NOT NULL,
    cohort CHAR(36),
    action VARCHAR(40) NOT NULL,
    target CHAR(36) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (actor_id) REFERENCES app_user(id),
    FOREIGN KEY (cohort) REFERENCES school_class(id),
    INDEX ix_audit_class (cohort, id)
);
