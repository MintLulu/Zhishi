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

# PowerShell may return multiple shim paths (for example /usr/bin/mysql and /bin/mysql).
# Select one executable explicitly; invoking an array makes the paths look like one invalid command.
$client = (Get-Command $MySql -CommandType Application | Select-Object -First 1).Source
$schema = 'zhishi_migration_test_' + [guid]::NewGuid().ToString('N')
$migrationPath = Join-Path (Split-Path -Parent $PSScriptRoot) 'server/src/main/resources/db/migration'
$migrations = Get-ChildItem -LiteralPath $migrationPath -File -Filter 'V*__*.sql' |
    Sort-Object { [int] ($_.BaseName -replace '^V(\d+)__.*$', '$1') }
if (!$migrations -or $migrations[0].Name -ne 'V1__initial_schema.sql') {
    throw 'Expected V1__initial_schema.sql as the first migration.'
}
for ($i = 0; $i -lt $migrations.Count; $i++) {
    $expectedPrefix = "V$($i + 1)__"
    if (!$migrations[$i].Name.StartsWith($expectedPrefix)) {
        throw "Expected migration prefix $expectedPrefix but found $($migrations[$i].Name)."
    }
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

    Apply-Migrations $migrations
    Invoke-TestSql @'
DELIMITER //
CREATE PROCEDURE assert_schema(IN verified BOOLEAN, IN detail VARCHAR(128))
BEGIN
    IF NOT COALESCE(verified, FALSE) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = detail;
    END IF;
END//

CREATE PROCEDURE assert_rejected_writes()
BEGIN
    DECLARE rejected BOOLEAN DEFAULT FALSE;

    BEGIN
        DECLARE CONTINUE HANDLER FOR 1062 SET rejected = TRUE;
        INSERT INTO app_user (id, account_norm, display_name, password_hash, role)
        VALUES ('admin-two', 'admin-two', '超级管理员', 'fixture-only', 'ADMIN');
    END;
    CALL assert_schema(rejected, 'Allowed a second administrator');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 3819 SET rejected = TRUE;
        INSERT INTO app_user (id, account_norm, display_name, password_hash, role)
        VALUES ('legacy-admin', 'legacy-admin', '超级管理员', 'fixture-only', 'SUPER_ADMIN');
    END;
    CALL assert_schema(rejected, 'Allowed the removed SUPER_ADMIN role');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 3819 SET rejected = TRUE;
        UPDATE app_user SET display_name = 'New nickname' WHERE id = 'admin';
    END;
    CALL assert_schema(rejected, 'Allowed changing the super administrator nickname');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1062 SET rejected = TRUE;
        INSERT INTO school_class (id, name, class_code) VALUES ('duplicate', 'Duplicate', 'Class-A');
    END;
    CALL assert_schema(rejected, 'Allowed an existing class code');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 3819 SET rejected = TRUE;
        UPDATE material SET owner_id = 'student' WHERE id = 'class-material';
    END;
    CALL assert_schema(rejected, 'Allowed a material to have two owners');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1452 SET rejected = TRUE;
        UPDATE material SET current_version_id = 'personal-version' WHERE id = 'class-material';
    END;
    CALL assert_schema(rejected, 'Allowed a current version from a different material');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1452 SET rejected = TRUE;
        INSERT INTO self_assessment (recitation_id, knowledge_point_id, version_id, rating)
        VALUES ('record', 'personal-point', 'class-version', 'MASTERED');
    END;
    CALL assert_schema(rejected, 'Allowed an assessment of a knowledge point from another version');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1452 SET rejected = TRUE;
        INSERT INTO class_assignments (id, class_id, author_id, material_id, title, due_at)
        VALUES ('assignment', 'class-b', 'admin', 'class-material', 'Assignment', '2030-01-01 00:00:00');
    END;
    CALL assert_schema(rejected, 'Allowed a class assignment to reference another class material');

    SET rejected = FALSE;
    BEGIN
        DECLARE CONTINUE HANDLER FOR 1062 SET rejected = TRUE;
        INSERT INTO post_reactions (post_id, kind, user_id) VALUES ('post', 'LIKE', 'student');
    END;
    CALL assert_schema(rejected, 'Allowed a duplicate reaction');
END//
DELIMITER ;

CALL assert_schema(
    (SELECT COUNT(*) = 0 FROM app_user) AND (SELECT COUNT(*) = 0 FROM school_class)
    AND (SELECT COUNT(*) = 0 FROM student_ai_settings) AND (SELECT COUNT(*) = 0 FROM class_ai_settings),
    'Migration seeded account, class, or API Key data'
);

INSERT INTO app_user (id, account_norm, display_name, password_hash, role)
VALUES ('admin', 'admin', '超级管理员', 'fixture-only', 'ADMIN'),
       ('student', 'student', 'Student', 'fixture-only', 'STUDENT');
INSERT INTO school_class (id, name, class_code) VALUES ('class-a', 'Class A', 'Class-A'), ('class-b', 'Class B', 'Class-B');
INSERT INTO course (id, course_no, name, created_by) VALUES ('course', '0001', 'Course', 'admin');
INSERT INTO material (id, class_id, owner_id, created_by, course_id, title, source_type, visibility)
VALUES ('class-material', 'class-a', NULL, 'admin', 'course', 'Class Material', 'TEACHER_CLASS', 'CLASS'),
       ('personal-material', NULL, 'student', 'student', 'course', 'Personal Material', 'STUDENT_PERSONAL', 'PRIVATE');
INSERT INTO material_version (id, material_id, version_no, title, extracted_text, checksum, parse_mode, parse_status, created_by)
VALUES ('class-version', 'class-material', 1, 'Class Material', 'Class text', SHA2('Class text', 256), 'MANUAL', 'READY', 'admin'),
       ('personal-version', 'personal-material', 1, 'Personal Material', 'Personal text', SHA2('Personal text', 256), 'MANUAL', 'READY', 'student');
UPDATE material SET current_version_id = 'class-version' WHERE id = 'class-material';
INSERT INTO knowledge_point (id, version_id, point_text, position_no, origin)
VALUES ('class-point', 'class-version', 'Class point', 0, 'MANUAL'),
       ('personal-point', 'personal-version', 'Personal point', 0, 'MANUAL');
INSERT INTO library_courses (id, owner_id, title) VALUES ('library', 'student', 'Library');
INSERT INTO library_chapters (id, course_id, title) VALUES ('chapter', 'library', 'Chapter');
INSERT INTO library_materials (chapter_id, material_id) VALUES ('chapter', 'class-material');
INSERT INTO recitation (id, user_id, version_id, mode, body, state, completed_at)
VALUES ('record', 'student', 'class-version', 'HINT', 'Recitation text', 'COMPLETED', CURRENT_TIMESTAMP(3));
INSERT INTO self_assessment (recitation_id, knowledge_point_id, version_id, rating)
VALUES ('record', 'class-point', 'class-version', 'MASTERED');
INSERT INTO posts (id, class_id, owner_id, recitation_id, text, tags)
VALUES ('post', 'class-a', 'student', 'record', 'Post text', JSON_ARRAY());
INSERT INTO post_reactions (post_id, kind, user_id)
VALUES ('post', 'LIKE', 'student'), ('post', 'BOOKMARK', 'student');

CALL assert_rejected_writes();
DELETE FROM library_courses WHERE id = 'library';
CALL assert_schema(
    (SELECT COUNT(*) = 0 FROM library_materials)
    AND (SELECT class_id = 'class-a' AND owner_id IS NULL FROM material WHERE id = 'class-material'),
    'Removing the library link did not preserve the original class material'
);
'@
    Write-Output 'Fresh schema and database constraints passed.'
} finally {
    try {
        if ($created) {
            Invoke-TestSql "DROP DATABASE $schema;" -WithoutSchema
        }
    } finally {
        [Console]::OutputEncoding = $previousConsoleEncoding
    }
}
