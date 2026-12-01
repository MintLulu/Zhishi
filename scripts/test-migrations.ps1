[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int] $Port = 3306,
    [string] $User = 'root',
    [string] $MySql = 'mysql'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$previousConsoleEncoding = [Console]::OutputEncoding
[Console]::OutputEncoding = $OutputEncoding

$client = (Get-Command $MySql -CommandType Application).Source
$schema = 'zhishi_migration_test_' + [guid]::NewGuid().ToString('N')
$migrationPath = Join-Path (Split-Path -Parent $PSScriptRoot) 'server/src/main/resources/db/migration'
$migrations = Get-ChildItem -LiteralPath $migrationPath -File -Filter 'V*__*.sql' |
    Sort-Object { [int] ($_.BaseName -replace '^V(\d+)__.*$', '$1') }
$baseMigrations = @($migrations | Where-Object { $_.Name -match '^V[12]__' })
$extensions = @($migrations | Where-Object { $_.Name -notmatch '^V[12]__' })
if ($baseMigrations.Count -ne 2 -or $extensions.Count -eq 0) {
    throw 'Expected two formal base migrations and at least one extension.'
}

function Invoke-TestSql([string] $Sql, [switch] $WithoutSchema) {
    $clientArgs = @(
        '--no-defaults', '--host=127.0.0.1', "--port=$Port", "--user=$User",
        '--protocol=TCP', '--default-character-set=utf8mb4', '--batch', '--skip-column-names'
    )
    if (!$WithoutSchema) {
        $clientArgs += "--database=$schema"
    }
    $Sql | & $client @clientArgs
    if ($LASTEXITCODE -ne 0) {
        throw "MySQL returned exit code $LASTEXITCODE."
    }
}

function Apply-Migrations($Files) {
    foreach ($file in $Files) {
        Invoke-TestSql (Get-Content -LiteralPath $file.FullName -Raw -Encoding utf8)
        Write-Output "Applied $($file.Name)"
    }
}

$created = $false
try {
    Invoke-TestSql "CREATE DATABASE $schema CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;" -WithoutSchema
    $created = $true

    Apply-Migrations $baseMigrations
    Invoke-TestSql @'
INSERT INTO app_user (id, account_norm, display_name, password_hash, role)
VALUES ('schema-spec-user', 'schema-test-user', 'Schema Test User', 'fixture-only', 'STUDENT'),
       ('schema-spec-teacher', 'schema-test-teacher', 'Schema Test Teacher', 'fixture-only', 'TEACHER');
INSERT INTO auth_session (id,user_id,access_digest,refresh_digest,access_expires,refresh_expires)
VALUES ('schema-spec-session','schema-spec-user',SHA2('fixture-access',256),SHA2('fixture-refresh',256),
        TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP(3)),TIMESTAMPADD(DAY,7,CURRENT_TIMESTAMP(3)));
INSERT INTO school_class (id, name, class_code_hash)
VALUES ('schema-spec-class', 'Schema Test Class', SHA2('schema-test-class',256)),
       ('schema-spec-class-two', 'Schema Test Class Two', SHA2('schema-test-class-two',256));
INSERT INTO class_membership (id, class_id, user_id, member_role, join_source)
VALUES ('schema-spec-member', 'schema-spec-class', 'schema-spec-user', 'STUDENT', 'CODE'),
       ('schema-spec-member-two', 'schema-spec-class-two', 'schema-spec-user', 'STUDENT', 'CODE');
INSERT INTO material (id,uploader_id,class_id,source_type,visibility)
VALUES ('schema-spec-material','schema-spec-user','schema-spec-class','STUDENT_PERSONAL','OWNER_AND_TEACHERS'),
       ('schema-spec-class-material','schema-spec-teacher','schema-spec-class','TEACHER_CLASS','CLASS');
INSERT INTO material_version (id,material_id,version_no,title,extracted_text,checksum,parse_mode,parse_status,created_by)
VALUES ('schema-spec-version','schema-spec-material',1,'Schema Test Title','Legacy text',SHA2('Legacy text',256),'MANUAL','SUCCESS','schema-spec-user'),
       ('schema-spec-empty-version','schema-spec-class-material',1,'Schema Test Class Title','Legacy class text',SHA2('Legacy class text',256),'MANUAL','SUCCESS','schema-spec-teacher');
UPDATE material SET current_version_id='schema-spec-version' WHERE id='schema-spec-material';
UPDATE material SET current_version_id='schema-spec-empty-version' WHERE id='schema-spec-class-material';
INSERT INTO knowledge_point (id,version_id,point_text,position_no,origin)
VALUES ('schema-spec-point-two','schema-spec-version','Second',2,'MANUAL'),
       ('schema-spec-point-one','schema-spec-version','First',1,'MANUAL');
INSERT INTO recitation (id,user_id,version_id,mode,body,state)
VALUES ('schema-spec-record','schema-spec-user','schema-spec-version','HINT','Legacy body','COMPLETED'),
       ('schema-spec-draft','schema-spec-user','schema-spec-version','CHALLENGE','Draft body','DRAFT');
INSERT INTO self_assessment (id,recitation_id,knowledge_point_id,result)
VALUES ('schema-spec-rating-two','schema-spec-record','schema-spec-point-two','MISSED'),
       ('schema-spec-rating-one','schema-spec-record','schema-spec-point-one','MASTERED');
INSERT INTO student_keyword (id,user_id,version_id,term)
VALUES ('schema-spec-keyword','schema-spec-user','schema-spec-version','Formal keyword');
'@

    $existingViews = Invoke-TestSql @'
SELECT COUNT(*) FROM information_schema.VIEWS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN ('accounts','materials','material_versions','recitations');
'@
    if ($existingViews -ne '0') {
        throw 'The formal base already exposed extension projections.'
    }

    Apply-Migrations $extensions
    Invoke-TestSql @'
DELIMITER //
CREATE PROCEDURE assert_migration(IN verified BOOLEAN, IN detail VARCHAR(128))
BEGIN
    IF NOT COALESCE(verified, FALSE) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = detail;
    END IF;
END//

CREATE PROCEDURE assert_rejected_changes()
BEGIN
    DECLARE readonly_rejected BOOLEAN DEFAULT FALSE;
    DECLARE orphan_rejected BOOLEAN DEFAULT FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1288 SET readonly_rejected = TRUE;
        UPDATE accounts SET name = 'Unexpected name' WHERE id = 'schema-spec-user';
    END;
    CALL assert_migration(readonly_rejected, 'Account projection accepted a write');

    BEGIN
        DECLARE CONTINUE HANDLER FOR 1452 SET orphan_rejected = TRUE;
        INSERT INTO audit (actor_id, cohort, action, target, reason)
        VALUES ('schema-spec-user', 'unknown-class', 'TEST', 'fixture', 'Test orphan rejection');
    END;
    CALL assert_migration(orphan_rejected, 'Audit accepted an unknown class');
END//
DELIMITER ;

CALL assert_migration((
    SELECT COUNT(*) = 1 FROM accounts
    WHERE id = 'schema-spec-user' AND username = 'schema-test-user' AND name = 'Schema Test User'
      AND role = 'STUDENT' AND enabled
), 'Account projection lost or duplicated an existing user');
CALL assert_migration((
    SELECT COUNT(*) = 1 FROM auth_session
    WHERE id = 'schema-spec-session' AND user_id = 'schema-spec-user' AND NOT revoked
      AND access_digest = SHA2('fixture-access',256) AND refresh_digest = SHA2('fixture-refresh',256)
), 'Existing formal authentication session changed');
CALL assert_migration((
    SELECT COUNT(*) = 4 FROM information_schema.VIEWS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN ('accounts','materials','material_versions','recitations')
      AND IS_UPDATABLE = 'NO'
), 'Expected four read-only projections');
CALL assert_migration((
    SELECT owner_id = 'schema-spec-user' AND cohort = 'schema-spec-class' AND NOT archived
       AND current_version = 'schema-spec-version'
    FROM materials WHERE id = 'schema-spec-material'
), 'Personal material projection is incorrect');
CALL assert_migration((
    SELECT owner_id IS NULL AND cohort = 'schema-spec-class' AND current_version = 'schema-spec-empty-version'
    FROM materials WHERE id = 'schema-spec-class-material'
), 'Class material projection is incorrect');
CALL assert_migration((
    SELECT version = 1 AND title = 'Schema Test Title' AND content = 'Legacy text' AND course = '未分类'
       AND JSON_LENGTH(points) = 2 AND JSON_UNQUOTE(JSON_EXTRACT(points,'$[0]')) = 'First'
       AND JSON_UNQUOTE(JSON_EXTRACT(points,'$[1]')) = 'Second'
    FROM material_versions WHERE id = 'schema-spec-version'
), 'Material version fields or ordered knowledge points are incorrect');
CALL assert_migration((
    SELECT JSON_LENGTH(points) = 0 FROM material_versions WHERE id = 'schema-spec-empty-version'
), 'Material without points did not yield an empty array');
CALL assert_migration((
    SELECT COUNT(*) = 1 FROM student_keyword
    WHERE id = 'schema-spec-keyword' AND user_id = 'schema-spec-user' AND term = 'Formal keyword'
), 'Existing canonical keyword changed');
CALL assert_migration((
    SELECT owner_id = 'schema-spec-user' AND state = 'COMPLETE' AND text = 'Legacy body'
       AND JSON_LENGTH(keywords) = 0 AND JSON_LENGTH(ratings) = 2
       AND JSON_UNQUOTE(JSON_EXTRACT(ratings,'$[0]')) = 'MASTERED'
       AND JSON_UNQUOTE(JSON_EXTRACT(ratings,'$[1]')) = 'MISSED'
    FROM recitations WHERE id = 'schema-spec-record'
), 'Completed recitation fields or ordered ratings are incorrect');
CALL assert_migration((
    SELECT COUNT(*) = 2 FROM recitation
    WHERE id IN ('schema-spec-record','schema-spec-draft')
      AND f3_flow IS NULL AND NOT challenge_sealed AND supplement_body IS NULL
), 'The F3 extension reclassified a legacy draft or history entry');
CALL assert_migration((
    SELECT state = 'DRAFT' AND JSON_LENGTH(keywords) = 0 AND JSON_LENGTH(ratings) = 0
    FROM recitations WHERE id = 'schema-spec-draft'
), 'Existing draft did not receive compatible defaults');

UPDATE recitation SET assessment_started = TRUE, keyword_snapshot = JSON_ARRAY('saved term')
WHERE id = 'schema-spec-draft';
CALL assert_migration((
    SELECT state = 'ASSESS' AND JSON_UNQUOTE(JSON_EXTRACT(keywords,'$[0]')) = 'saved term'
    FROM recitations WHERE id = 'schema-spec-draft'
), 'Assessment state or keyword snapshot is incorrect');

UPDATE recitation SET deleted = TRUE WHERE id = 'schema-spec-record';
CALL assert_migration((
    SELECT state = 'DELETED' FROM recitations WHERE id = 'schema-spec-record'
), 'Deletion did not supersede a completed recitation in the projection');

INSERT INTO reviews (id,owner_id,version_id,point_idx,rating,due)
VALUES ('schema-spec-review','schema-spec-user','schema-spec-version',0,'MISSED',CURRENT_DATE());
INSERT INTO learning_tasks (id,owner_id,title,notes)
VALUES ('schema-spec-task','schema-spec-user','Synthetic task','');
UPDATE recitation SET review_id = 'schema-spec-review', task_id = 'schema-spec-task'
WHERE id = 'schema-spec-draft';
INSERT INTO studies (id,owner_id,mode,goal,last_ms,summary,task_id)
VALUES ('schema-spec-study','schema-spec-user','STRICT',25,0,'','schema-spec-task');
INSERT INTO review_history (id,review_id,recitation_id,action,due)
VALUES ('schema-spec-history','schema-spec-review','schema-spec-draft','COMPLETE',CURRENT_DATE());
CALL assert_migration((
    SELECT COUNT(*) = 1
    FROM recitations r
    JOIN reviews v ON v.id = r.review_id AND v.point_idx = 0
    JOIN review_history h ON h.review_id = v.id AND h.recitation_id = r.id
    JOIN studies s ON s.task_id = r.task_id
    WHERE r.id = 'schema-spec-draft'
), 'Review history or the task link did not use the canonical record');

DELETE FROM learning_tasks WHERE id = 'schema-spec-task';
CALL assert_migration((
    SELECT r.task_id IS NULL AND s.task_id IS NULL
    FROM recitation r JOIN studies s ON s.owner_id = r.user_id
    WHERE r.id = 'schema-spec-draft' AND s.id = 'schema-spec-study'
), 'Deleting a task did not clear the linked learning records');

CALL assert_migration((
    SELECT COUNT(*) = 5 FROM information_schema.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA = DATABASE() AND COLUMN_NAME = 'cohort' AND REFERENCED_TABLE_NAME = 'school_class'
), 'Expected all extension cohort columns to reference formal school classes');
CALL assert_rejected_changes();
'@
    Write-Output 'V1/V2 upgrade, read-only projections, and extension foreign keys passed.'
} finally {
    try {
        if ($created) {
            Invoke-TestSql "DROP DATABASE $schema;" -WithoutSchema
        }
    } finally {
        [Console]::OutputEncoding = $previousConsoleEncoding
    }
}
