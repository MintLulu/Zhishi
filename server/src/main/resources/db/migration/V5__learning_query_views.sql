-- Read-only projections for the extension module's query and response formats.
CREATE ALGORITHM = TEMPTABLE SQL SECURITY INVOKER VIEW accounts AS
SELECT id,
       account_norm AS username,
       display_name AS name,
       role,
       status = 'ACTIVE' AS enabled,
       created_at AS created
FROM app_user;

CREATE ALGORITHM = TEMPTABLE SQL SECURITY INVOKER VIEW materials AS
SELECT id,
       CASE WHEN source_type = 'STUDENT_PERSONAL' THEN uploader_id END AS owner_id,
       class_id AS cohort,
       state = 'ARCHIVED' AS archived,
       current_version_id AS current_version
FROM material;

CREATE ALGORITHM = TEMPTABLE SQL SECURITY INVOKER VIEW material_versions AS
SELECT v.id,
       v.material_id,
       v.version_no AS version,
       v.title,
       v.extracted_text AS content,
       COALESCE((
           SELECT JSON_ARRAYAGG(p.point_text) OVER (
               ORDER BY p.position_no ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
           )
           FROM knowledge_point p
           WHERE p.version_id = v.id
           LIMIT 1
       ), JSON_ARRAY()) AS points,
       v.created_at AS created,
       v.course
FROM material_version v;

CREATE ALGORITHM = TEMPTABLE SQL SECURITY INVOKER VIEW recitations AS
SELECT r.id,
       r.user_id AS owner_id,
       r.version_id,
       r.mode,
       COALESCE(r.keyword_snapshot, JSON_ARRAY()) AS keywords,
       r.body AS text,
       COALESCE((
           SELECT JSON_ARRAYAGG(a.result) OVER (
               ORDER BY p.position_no ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
           )
           FROM self_assessment a
           JOIN knowledge_point p ON p.id = a.knowledge_point_id AND p.version_id = r.version_id
           WHERE a.recitation_id = r.id
           LIMIT 1
       ), JSON_ARRAY()) AS ratings,
       CASE
           WHEN r.deleted THEN 'DELETED'
           WHEN r.state = 'COMPLETED' THEN 'COMPLETE'
           WHEN r.assessment_started THEN 'ASSESS'
           ELSE 'DRAFT'
       END AS state,
       r.revision,
       r.review_id,
       r.task_id,
       r.created_at AS created,
       r.updated_at AS updated
FROM recitation r;
