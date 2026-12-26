package cn.zhishi.admin;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.DisplayNames;
import cn.zhishi.account.PasswordResetAuth;
import cn.zhishi.account.Tokens;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.classes.JoinCodes;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.common.ApiSupport.forbidden;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1/admin")
public class Admin {
    private static final String MEMBERS = """
        FROM class_membership m JOIN app_user a ON a.id=m.user_id
        WHERE m.class_id=? AND m.state='ACTIVE' AND a.status<>'DELETED'
        """;
    private final Store db;
    private final ClassScope scope;
    private final Materials materials;
    private final CredentialsIssuer credentials;

    public Admin(Store db, ClassScope scope, Materials materials, CredentialsIssuer credentials) {
        this.db = db;
        this.scope = scope;
        this.materials = materials;
        this.credentials = credentials;
    }

    private CredentialsIssuer.Issued rotateCredentials(String userId) {
        var issued = credentials.issue();
        db.run("UPDATE app_user SET password_hash=?,password_setup_digest=?,must_change_password=TRUE WHERE id=?",
            issued.passwordHash(), issued.setupDigest(), userId);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", userId);
        return issued;
    }

    @GetMapping("/classes")
    public Object classes() {
        String role = viewer().role();
        if ("ADMIN".equals(role)) {
            return db.list("SELECT id,name,class_code AS joinCode,status FROM school_class WHERE status<>'DELETED' ORDER BY name,id");
        }
        if ("TEACHER".equals(role)) {
            return db.list("""
                SELECT c.id,c.name,c.class_code AS joinCode
                FROM school_class c JOIN class_membership m ON m.class_id=c.id
                WHERE m.user_id=? AND m.state='ACTIVE' AND c.status='ACTIVE'
                ORDER BY c.name,c.id
                """, viewer().id());
        }
        return db.list("""
            SELECT c.id,c.name FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE m.user_id=? AND m.state='ACTIVE'
              AND EXISTS (SELECT 1 FROM app_user teacher WHERE teacher.id=m.user_id AND teacher.role='TEACHER')
              AND c.status='ACTIVE'
            ORDER BY c.name,c.id
            """, viewer().id());
    }

    /** 超管专用：全部未逻辑删除的班级（含已禁用），附带师生统计，供班级管理页使用 */
    @GetMapping("/classes/all")
    public Object allClasses() {
        requireSuper();
        return db.list("""
            SELECT c.id,c.name,c.class_code AS joinCode,c.status,c.created_at AS createdAt,
                (SELECT COUNT(*) FROM class_membership m JOIN app_user u ON u.id=m.user_id
                 WHERE m.class_id=c.id AND m.state='ACTIVE' AND u.role='TEACHER' AND u.status<>'DELETED') AS teacherCount,
                (SELECT COUNT(*) FROM class_membership m JOIN app_user u ON u.id=m.user_id
                 WHERE m.class_id=c.id AND m.state='ACTIVE' AND u.role='STUDENT' AND u.status<>'DELETED') AS studentCount
            FROM school_class c
            WHERE c.status<>'DELETED'
            ORDER BY c.status DESC,c.name,c.id
            """).stream().map(Admin::formatTimestamps).toList();
    }

    @GetMapping("/classes/{classId}/members")
    public Object members(@PathVariable String classId,
                          @RequestParam(defaultValue = "") String q,
                          @RequestParam(defaultValue = "") String role,
                          @RequestParam(defaultValue = "") String status) {
        scope.requireReadable(classId);
        String term = text(q, "搜索词", 80, false);
        String roleFilter = role == null ? "" : role.strip().toUpperCase();
        String statusFilter = status == null ? "" : status.strip().toUpperCase();
        var sql = new StringBuilder("""
            SELECT a.id,a.account_norm AS account,a.display_name AS displayName,
                a.role AS role,a.status,a.status='ACTIVE' AS enabled,
                a.created_at AS createdAt,m.joined_at AS joinedAt
            """ + MEMBERS);
        var args = new ArrayList<Object>();
        args.add(classId);
        if (!term.isEmpty()) {
            sql.append(" AND (LOCATE(?,a.account_norm)>0 OR LOCATE(?,a.display_name)>0)");
            args.add(term);
            args.add(term);
        }
        if ("TEACHER".equals(roleFilter) || "STUDENT".equals(roleFilter)) {
            sql.append(" AND a.role=?");
            args.add(roleFilter);
        }
        if ("ACTIVE".equals(statusFilter) || "DISABLED".equals(statusFilter)) {
            sql.append(" AND a.status=?");
            args.add(statusFilter);
        }
        sql.append(" ORDER BY FIELD(a.role,'TEACHER','STUDENT'),m.joined_at,a.id");
        return db.list(sql.toString(), args.toArray()).stream()
            .map(row -> db.booleans(formatTimestamps(row), "enabled"))
            .toList();
    }

    @GetMapping("/classes/{classId}/materials")
    public Object materials(@PathVariable String classId) {
        scope.requireReadable(classId);
        return materials.classroomMaterials(classId);
    }

    @GetMapping("/classes/{classId}/knowledge-point-progress")
    public Object progress(@PathVariable String classId, @RequestParam String versionId) {
        scope.requireReadable(classId);
        requireClassVersion(classId, versionId);
        var items=db.list("""
            WITH roster AS (
                SELECT cm.user_id
                FROM class_membership cm JOIN app_user learner ON learner.id=cm.user_id
                WHERE cm.class_id=? AND cm.state='ACTIVE' AND learner.role='STUDENT' AND learner.status IN ('ACTIVE','DISABLED')
            ), recent AS (
                SELECT r.id,r.user_id,
                       ROW_NUMBER() OVER(PARTITION BY r.user_id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM recitation r JOIN roster ro ON ro.user_id=r.user_id
                WHERE r.version_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            )
            SELECT p.id AS knowledgePointId,p.point_text AS pointText,
                (SELECT COUNT(*) FROM roster) AS studentCount,
                COUNT(CASE WHEN a.rating='MASTERED' THEN 1 END) AS mastered,
                COUNT(CASE WHEN a.rating='MISSED' THEN 1 END) AS missed,
                COUNT(CASE WHEN a.rating='UNSURE' THEN 1 END) AS unsure,
                COUNT(a.rating) AS assessed,
                (SELECT COUNT(*) FROM roster)-COUNT(a.rating) AS unassessed,
                MAX(a.assessed_at) AS lastAssessedAt
            FROM knowledge_point p LEFT JOIN self_assessment a ON a.knowledge_point_id=p.id
              AND a.recitation_id IN (SELECT id FROM recent WHERE rank_no=1)
            WHERE p.version_id=? GROUP BY p.id,p.point_text,p.position_no ORDER BY p.position_no
            """, classId, versionId, versionId);
        items.forEach(Admin::formatTimestamps);
        return Map.of("items", items);
    }

    /** 班级掌握情况明细矩阵：仅返回学生×知识点自评等级，严禁暴露复述正文与草稿 */
    @GetMapping("/classes/{classId}/knowledge-point-progress/details")
    public Object progressDetails(@PathVariable String classId, @RequestParam String versionId) {
        scope.requireReadable(classId);
        String validVersionId = requireClassVersion(classId, versionId);
        var points = db.list("""
            SELECT id AS knowledgePointId,point_text AS pointText,position_no AS positionNo
            FROM knowledge_point WHERE version_id=? ORDER BY position_no,id
            """, validVersionId);
        var learners = db.list("""
            SELECT a.id AS studentId,a.account_norm AS account,a.display_name AS displayName
            FROM class_membership cm JOIN app_user a ON a.id=cm.user_id
            WHERE cm.class_id=? AND cm.state='ACTIVE' AND a.role='STUDENT' AND a.status IN ('ACTIVE','DISABLED')
            ORDER BY a.display_name,a.account_norm,a.id
            """, classId);
        var assessments = db.list("""
            WITH recent AS (
                SELECT r.id,r.user_id,
                       ROW_NUMBER() OVER(PARTITION BY r.user_id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM recitation r
                JOIN class_membership cm ON cm.user_id=r.user_id AND cm.class_id=?
                  AND cm.state='ACTIVE'
                JOIN app_user learner ON learner.id=cm.user_id AND learner.role='STUDENT' AND learner.status IN ('ACTIVE','DISABLED')
                WHERE r.version_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            )
            SELECT rc.user_id AS studentId,a.knowledge_point_id AS knowledgePointId,a.rating,a.assessed_at AS assessedAt
            FROM recent rc JOIN self_assessment a ON a.recitation_id=rc.id
            WHERE rc.rank_no=1
            """, classId, validVersionId);
        Map<String, Map<String, String>> byStudent = new HashMap<>();
        Map<String, Map<String, String>> timesByStudent = new HashMap<>();
        for (var row : assessments) {
            String studentId=""+row.get("studentId");
            String pointId=""+row.get("knowledgePointId");
            byStudent.computeIfAbsent(studentId, key -> new LinkedHashMap<>()).put(pointId, "" + row.get("rating"));
            Object assessedAt=row.get("assessedAt");
            timesByStudent.computeIfAbsent(studentId, key -> new LinkedHashMap<>()).put(pointId,
                assessedAt instanceof Timestamp timestamp ? timestamp.toInstant().toString() : Objects.toString(assessedAt,null));
        }
        List<Map<String, Object>> studentRows = new ArrayList<>();
        for (var learner : learners) {
            String studentId = "" + learner.get("studentId");
            Map<String, String> ratings = byStudent.getOrDefault(studentId, Map.of());
            int mastered = 0, unsure = 0, missed = 0;
            for (String rating : ratings.values()) {
                if ("MASTERED".equals(rating)) mastered++;
                else if ("UNSURE".equals(rating)) unsure++;
                else if ("MISSED".equals(rating)) missed++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("studentId", studentId);
            item.put("account", learner.get("account"));
            item.put("displayName", learner.get("displayName"));
            item.put("mastered", mastered);
            item.put("unsure", unsure);
            item.put("missed", missed);
            item.put("assessed", mastered + unsure + missed);
            item.put("unassessed", Math.max(0, points.size() - ratings.size()));
            item.put("ratings", ratings);
            item.put("assessmentTimes", timesByStudent.getOrDefault(studentId, Map.of()));
            studentRows.add(item);
        }
        return Map.of("points", points, "students", studentRows);
    }

    @GetMapping("/users")
    public Object users(@RequestParam(defaultValue = "") String q) {
        String term = text(q, "搜索词", 80, false);
        return db.list("""
            SELECT a.id,a.account_norm AS username,a.display_name AS name,a.status='ACTIVE' AS enabled,a.created_at AS created
            """ + MEMBERS + """
             AND a.role='STUDENT' AND (LOCATE(?,a.account_norm)>0 OR LOCATE(?,a.display_name)>0 OR ?='')
             ORDER BY a.created_at DESC LIMIT 150
            """, viewer().cohort(), term, term, term).stream().map(row -> db.booleans(row, "enabled")).toList();
    }

    @PutMapping("/users/{id}")
    @Transactional
    public Object toggle(@PathVariable String id, @RequestBody Map<String, Object> input) {
        if (!PasswordResetAuth.canToggleClassStudent(viewer().role())) throw forbidden("无权停用该学生账号");
        if (!(input.get("enabled") instanceof Boolean enabled)) throw bad("请指定账号状态");
        String reason = str(input, "reason", 500, true);
        var row = db.row("SELECT a.status " + MEMBERS + " AND a.id=? AND a.role='STUDENT' FOR UPDATE",
            viewer().cohort(), id);
        String status = enabled ? "ACTIVE" : "DISABLED";
        if (status.equals(row.get("status"))) return ok();
        db.run("UPDATE app_user SET status=? WHERE id=?", status, id);
        if (!enabled) db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", id);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,?,'SUCCESS')",
            viewer().id(), enabled ? "USER_RESTORE" : "USER_DISABLE", id, reason, viewer().cohort());
        return ok();
    }

    @PutMapping("/users/{id}/password")
    @Transactional
    public Object resetPassword(@PathVariable String id) {
        if (!PasswordResetAuth.canResetClassStudent(viewer().role())) throw forbidden("无权重置该学生密码");
        if (PasswordResetAuth.canResetAnyAccount(viewer().role())) {
            db.row("SELECT id FROM app_user WHERE id=? AND role='STUDENT' AND status='ACTIVE' FOR UPDATE", id);
        } else {
            db.row("SELECT a.id " + MEMBERS + " AND a.id=? AND a.role='STUDENT' AND a.status='ACTIVE' FOR UPDATE",
                viewer().cohort(), id);
        }
        var issued = rotateCredentials(id);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,?,'SUCCESS')",
            viewer().id(), "USER_PASSWORD_RESET", id, "已签发初始登录口令", viewer().cohort());
        return issued.payload(id);
    }

    private void requireSuper() {
        if (!"ADMIN".equals(viewer().role())) throw forbidden("仅超级管理员可执行此操作");
    }

    // ===== 超级管理员：教师（普通管理员）账号与班级分配 =====

    @GetMapping("/admins")
    public Object admins() {
        requireSuper();
        Map<String, List<String>> assignedNames = new HashMap<>();
        Map<String, List<String>> assignedIds = new HashMap<>();
        loadActiveClassLinks("TEACHER", assignedIds, assignedNames);
        return db.list("""
            SELECT a.id,a.account_norm AS account,a.display_name AS displayName,a.role,a.status,
                a.status='ACTIVE' AS enabled,a.must_change_password AS mustChangePassword,
                a.created_at AS createdAt
            FROM app_user a WHERE a.role IN ('ADMIN','TEACHER') AND a.status<>'DELETED'
            ORDER BY a.created_at,a.id
            """).stream().map(row -> {
                formatTimestamps(row);
                row.put("classNames", assignedNames.getOrDefault("" + row.get("id"), List.of()));
                row.put("classIds", assignedIds.getOrDefault("" + row.get("id"), List.of()));
                return db.booleans(row, "enabled", "mustChangePassword");
            }).toList();
    }

    @PostMapping("/admins")
    @Transactional
    public Object createAdmin(@RequestBody Map<String, Object> input) {
        requireSuper();
        String account = str(input, "account", 254, true);
        String displayName = DisplayNames.require(str(input, "displayName", 80, true), "TEACHER");
        String id = UUID.randomUUID().toString();
        var issued = credentials.issue();
        try {
            db.run("INSERT INTO app_user(id,account_norm,display_name,password_hash,password_setup_digest,role,status,must_change_password) VALUES(?,?,?,?,?,'TEACHER','ACTIVE',TRUE)",
                id, Tokens.requireAccount(account), displayName, issued.passwordHash(), issued.setupDigest());
        } catch (DataIntegrityViolationException e) {
            throw conflict("账号已存在，请换一个账号名");
        }
        if (input.get("classIds") instanceof List<?> rawList) {
            syncUserClasses(id, cleanIds(rawList));
        }
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
            viewer().id(), "ADMIN_CREATE", id, "已签发初始登录口令");
        return issued.payload(id);
    }

    @PutMapping("/admins/{id}")
    @Transactional
    public Object updateAdmin(@PathVariable String id, @RequestBody Map<String, Object> input) {
        requireSuper();
        var target = db.row("SELECT id,role,status FROM app_user WHERE id=? AND role IN ('ADMIN','TEACHER') AND status<>'DELETED' FOR UPDATE", id);
        if (input.containsKey("classIds")) {
            if (!"TEACHER".equals(target.get("role"))) throw forbidden("仅可为教师分配班级");
            if (!(input.get("classIds") instanceof List<?>)) throw bad("请指定要分配的班级列表");
        }
        boolean changed = false;
        if (input.get("displayName") instanceof String name && !name.isBlank()) {
            if ("ADMIN".equals(target.get("role"))) throw forbidden("不能修改超级管理员名称");
            db.run("UPDATE app_user SET display_name=? WHERE id=?", DisplayNames.require(str(input, "displayName", 80, true), "TEACHER"), id);
            changed = true;
        }
        if (input.get("enabled") instanceof Boolean enabled) {
            if ("ADMIN".equals(target.get("role"))) throw forbidden("不能停用超级管理员");
            if (id.equals(viewer().id())) throw bad("不能停用自己的账号");
            String status = enabled ? "ACTIVE" : "DISABLED";
            if (!status.equals(target.get("status"))) {
                db.run("UPDATE app_user SET status=? WHERE id=?", status, id);
                if (!enabled) db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", id);
                changed = true;
            }
        }
        if (input.get("classIds") instanceof List<?> rawList) {
            syncUserClasses(id, cleanIds(rawList));
            changed = true;
        }
        if (changed) {
            String reason = str(input, "reason", 500, false);
            if (reason.isBlank()) reason = "更新管理员信息";
            db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
                viewer().id(), "ADMIN_UPDATE", id, reason);
        }
        return ok();
    }

    @PutMapping("/admins/{id}/password")
    @Transactional
    public Object resetAdminPassword(@PathVariable String id) {
        requireSuper();
        db.row("SELECT id FROM app_user WHERE id=? AND role='TEACHER' AND status='ACTIVE' FOR UPDATE", id);
        var issued = rotateCredentials(id);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
            viewer().id(), "ADMIN_PASSWORD_RESET", id, "已签发初始登录口令");
        return issued.payload(id);
    }

    /** 超管逻辑删除教师账号：吊销全部会话、移出全部班级、默认列表隐藏 */
    @DeleteMapping("/admins/{id}")
    @Transactional
    public Object deleteAdmin(@PathVariable String id, @RequestParam(defaultValue = "") String reason) {
        requireSuper();
        var target = db.row("SELECT id,role,status FROM app_user WHERE id=? AND role IN ('ADMIN','TEACHER') AND status<>'DELETED' FOR UPDATE", id);
        if ("ADMIN".equals(target.get("role"))) throw forbidden("不能删除超级管理员");
        if (id.equals(viewer().id())) throw bad("不能删除自己的账号");
        String note = text(reason, "删除原因", 500, false);
        if (note.isEmpty()) note = "超管逻辑删除教师账号";
        logicalDeleteUser(id, "ADMIN_DELETE", note);
        return ok();
    }

    /** 超管批量操作教师账号（启用/停用/重置密码/逻辑删除） */
    @PostMapping("/admins/batch")
    @Transactional
    public Object batchAdmins(@RequestBody Map<String, Object> input) {
        requireSuper();
        return batchOperateUsers(input, "TEACHER");
    }

    /** 超管为教师分配可管理的班级（多对多），统一写入 class_membership */
    @PutMapping("/admins/{id}/classes")
    @Transactional
    public Object assignClasses(@PathVariable String id, @RequestBody Map<String, Object> input) {
        requireSuper();
        db.row("SELECT id FROM app_user WHERE id=? AND role='TEACHER' AND status<>'DELETED' FOR UPDATE", id);
        if (!(input.get("classIds") instanceof List<?> rawList)) throw bad("请指定要分配的班级列表");
        List<String> classIds = cleanIds(rawList);
        syncUserClasses(id, classIds);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
            viewer().id(), "ADMIN_CLASS_ASSIGN", id, "设置可管理班级，共 " + classIds.size() + " 个");
        return ok();
    }

    // ===== 超级管理员：全局学生管理 =====

    @GetMapping("/global/students")
    public Object globalStudents(@RequestParam(defaultValue = "") String q,
                                 @RequestParam(defaultValue = "") String status,
                                 @RequestParam(defaultValue = "") String classId) {
        requireSuper();
        String term = text(q, "搜索词", 80, false);
        String statusFilter = status == null ? "" : status.strip().toUpperCase();
        String classFilter = classId == null ? "" : classId.strip();
        Map<String, List<String>> classIds = new HashMap<>();
        Map<String, List<String>> classNames = new HashMap<>();
        loadActiveClassLinks("STUDENT", classIds, classNames);
        var sql = new StringBuilder("""
            SELECT a.id,a.account_norm AS account,a.display_name AS displayName,a.role,a.status,
                a.status='ACTIVE' AS enabled,a.must_change_password AS mustChangePassword,
                a.created_at AS createdAt
            FROM app_user a
            WHERE a.role='STUDENT' AND a.status<>'DELETED'
            """);
        var args = new ArrayList<Object>();
        if (!term.isEmpty()) {
            sql.append(" AND (LOCATE(?,a.account_norm)>0 OR LOCATE(?,a.display_name)>0)");
            args.add(term);
            args.add(term);
        }
        if ("ACTIVE".equals(statusFilter) || "DISABLED".equals(statusFilter)) {
            sql.append(" AND a.status=?");
            args.add(statusFilter);
        }
        if (!classFilter.isEmpty()) {
            sql.append(" AND EXISTS (SELECT 1 FROM class_membership m WHERE m.user_id=a.id AND m.class_id=? AND m.state='ACTIVE')");
            args.add(identifier(classFilter, "classId"));
        }
        sql.append(" ORDER BY a.created_at DESC,a.id LIMIT 500");
        return db.list(sql.toString(), args.toArray()).stream().map(row -> {
            formatTimestamps(row);
            String uid = "" + row.get("id");
            row.put("classIds", classIds.getOrDefault(uid, List.of()));
            row.put("classNames", classNames.getOrDefault(uid, List.of()));
            return db.booleans(row, "enabled", "mustChangePassword");
        }).toList();
    }

    @PostMapping("/global/students")
    @Transactional
    public Object createGlobalStudent(@RequestBody Map<String, Object> input) {
        requireSuper();
        String account = str(input, "account", 254, true);
        String displayName = DisplayNames.require(str(input, "displayName", 80, true), "STUDENT");
        String id = UUID.randomUUID().toString();
        var issued = credentials.issue();
        try {
            db.run("INSERT INTO app_user(id,account_norm,display_name,password_hash,password_setup_digest,role,status,must_change_password) VALUES(?,?,?,?,?,'STUDENT','ACTIVE',TRUE)",
                id, Tokens.requireAccount(account), displayName, issued.passwordHash(), issued.setupDigest());
        } catch (DataIntegrityViolationException e) {
            throw conflict("账号已存在，请换一个账号名");
        }
        if (input.get("classIds") instanceof List<?> rawList) {
            syncUserClasses(id, cleanIds(rawList));
        }
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
            viewer().id(), "STUDENT_CREATE", id, "已签发初始登录口令");
        return issued.payload(id);
    }

    @PutMapping("/global/students/{id}")
    @Transactional
    public Object updateGlobalStudent(@PathVariable String id, @RequestBody Map<String, Object> input) {
        requireSuper();
        var target = db.row("SELECT id,status FROM app_user WHERE id=? AND role='STUDENT' AND status<>'DELETED' FOR UPDATE", id);
        boolean changed = false;
        if (input.get("displayName") instanceof String name && !name.isBlank()) {
            db.run("UPDATE app_user SET display_name=? WHERE id=?", DisplayNames.require(str(input, "displayName", 80, true), "STUDENT"), id);
            changed = true;
        }
        if (input.get("enabled") instanceof Boolean enabled) {
            String status = enabled ? "ACTIVE" : "DISABLED";
            if (!status.equals(target.get("status"))) {
                db.run("UPDATE app_user SET status=? WHERE id=?", status, id);
                if (!enabled) db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", id);
                changed = true;
            }
        }
        if (input.get("classIds") instanceof List<?> rawList) {
            syncUserClasses(id, cleanIds(rawList));
            changed = true;
        }
        if (changed) {
            String reason = str(input, "reason", 500, false);
            if (reason.isBlank()) reason = "更新学生账号信息";
            db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
                viewer().id(), "STUDENT_UPDATE", id, reason);
        }
        return ok();
    }

    @PutMapping("/global/students/{id}/password")
    @Transactional
    public Object resetGlobalStudentPassword(@PathVariable String id) {
        requireSuper();
        db.row("SELECT id FROM app_user WHERE id=? AND role='STUDENT' AND status='ACTIVE' FOR UPDATE", id);
        var issued = rotateCredentials(id);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
            viewer().id(), "USER_PASSWORD_RESET", id, "已签发初始登录口令");
        return issued.payload(id);
    }

    @DeleteMapping("/global/students/{id}")
    @Transactional
    public Object deleteGlobalStudent(@PathVariable String id, @RequestParam(defaultValue = "") String reason) {
        requireSuper();
        db.row("SELECT id FROM app_user WHERE id=? AND role='STUDENT' AND status<>'DELETED' FOR UPDATE", id);
        String note = text(reason, "删除原因", 500, false);
        if (note.isEmpty()) note = "超管逻辑删除学生账号";
        logicalDeleteUser(id, "STUDENT_DELETE", note);
        return ok();
    }

    @PostMapping("/global/students/batch")
    @Transactional
    public Object batchGlobalStudents(@RequestBody Map<String, Object> input) {
        requireSuper();
        return batchOperateUsers(input, "STUDENT");
    }

    // ===== 超级管理员：班级管理 =====

    private static String joinCode() {
        return JoinCodes.generate();
    }

    @PostMapping("/classes")
    @Transactional
    public Object createClass(@RequestBody Map<String, Object> input) {
        requireSuper();
        String name = str(input, "name", 120, true);
        String code = input.get("joinCode") instanceof String custom && !custom.isBlank()
            ? JoinCodes.custom(custom) : joinCode();
        String id = UUID.randomUUID().toString();
        try {
            db.run("INSERT INTO school_class(id,name,class_code,join_policy,status) VALUES(?,?,?,'OPEN','ACTIVE')",
                id, name, code);
        } catch (DataIntegrityViolationException e) {
            throw conflict("入班码已被使用，请换一个");
        }
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'CLASS',?,?,?,'SUCCESS')",
            viewer().id(), "CLASS_CREATE", id, "新增班级：" + name, id);
        return Map.of("id", id, "name", name, "joinCode", code);
    }

    @PutMapping("/classes/{classId}")
    @Transactional
    public Object updateClass(@PathVariable String classId, @RequestBody Map<String, Object> input) {
        // 入班码重置下放：纯重置请求（仅 resetJoinCode[+reason]，不带改名/禁用/自定义码）按班级授权放行，
        // 教师可重置所属班级的入班码，但班级改名、禁用、自定义入班码仅超管可执行
        boolean resetOnly = Boolean.TRUE.equals(input.get("resetJoinCode"))
            && input.keySet().stream().allMatch(key -> key.equals("resetJoinCode") || key.equals("reason"));
        if (resetOnly && "TEACHER".equals(viewer().role())) scope.require(classId); else requireSuper();
        var target = db.row("SELECT id,name,status FROM school_class WHERE id=? AND status<>'DELETED' FOR UPDATE", classId);
        if ("DISABLED".equals(target.get("status")) && !("ACTIVE".equals(input.get("status"))
                && input.keySet().stream().allMatch(key -> key.equals("status") || key.equals("reason")))) {
            throw forbidden("禁用班级的数据已冻结，请先恢复班级");
        }
        String newCode = null;
        boolean changed = false;
        if (input.get("name") instanceof String name && !name.isBlank()) {
            db.run("UPDATE school_class SET name=? WHERE id=?", str(input, "name", 120, true), classId);
            changed = true;
        }
        if (input.get("joinCode") instanceof String custom && !custom.isBlank()) {
            newCode = JoinCodes.custom(custom);
            try {
                db.run("UPDATE school_class SET class_code=? WHERE id=?", newCode, classId);
            } catch (DataIntegrityViolationException e) {
                throw conflict("入班码已被使用，请换一个");
            }
            changed = true;
        }
        if (Boolean.TRUE.equals(input.get("resetJoinCode"))) {
            newCode = joinCode();
            db.run("UPDATE school_class SET class_code=? WHERE id=?", newCode, classId);
            changed = true;
        }
        if (input.get("status") instanceof String status && List.of("ACTIVE", "DISABLED").contains(status)
                && !status.equals(target.get("status"))) {
            db.run("UPDATE school_class SET status=? WHERE id=?", status, classId);
            changed = true;
        }
        if (changed) {
            String reason = str(input, "reason", 500, false);
            if (reason.isBlank()) reason = Boolean.TRUE.equals(input.get("resetJoinCode")) ? "重置入班码，旧码立即失效" : "更新班级信息";
            db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'CLASS',?,?,?,'SUCCESS')",
                viewer().id(), "CLASS_UPDATE", classId, reason, classId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", classId);
        if (newCode != null) result.put("joinCode", newCode);
        return result;
    }

    /** 超管逻辑删除班级：置为 DELETED，隐藏列表并禁止入班与操作，保留审计与外键记录 */
    @DeleteMapping("/classes/{classId}")
    @Transactional
    public Object deleteClass(@PathVariable String classId, @RequestParam(defaultValue = "") String reason) {
        requireSuper();
        var target = db.row("SELECT id,name,status FROM school_class WHERE id=? AND status<>'DELETED' FOR UPDATE", classId);
        if (!"ACTIVE".equals(target.get("status"))) throw forbidden("禁用班级的数据已冻结，请先恢复班级");
        String note = text(reason, "删除原因", 500, false);
        if (note.isEmpty()) note = "超管逻辑删除班级：" + target.get("name");
        db.run("UPDATE school_class SET status='DELETED',join_policy='CLOSED' WHERE id=?", classId);
        db.run("UPDATE class_membership SET state='REMOVED' WHERE class_id=? AND state='ACTIVE'", classId);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'CLASS',?,?,?,'SUCCESS')",
            viewer().id(), "CLASS_DELETE", classId, note, classId);
        return ok();
    }

    /** 超管调整师生；教师仅调整所管启用班级中的学生。 */
    @PostMapping("/classes/{classId}/members/batch")
    @Transactional
    public Object batchClassMembers(@PathVariable String classId, @RequestBody Map<String, Object> input) {
        boolean teacher = "TEACHER".equals(viewer().role());
        if (!teacher) requireSuper();
        var classroom = db.row("SELECT id,status FROM school_class WHERE id=? AND status<>'DELETED' FOR UPDATE", classId);
        if (!"ACTIVE".equals(classroom.get("status"))) throw forbidden("禁用班级的数据已冻结，不能调整成员");
        if (teacher && db.find("""
            SELECT m.id FROM class_membership m JOIN app_user a ON a.id=m.user_id
            WHERE m.class_id=? AND m.user_id=? AND m.state='ACTIVE' AND a.role='TEACHER' AND a.status='ACTIVE'
            FOR UPDATE
            """, classId, viewer().id()).isEmpty()) throw forbidden("没有该班级的管理权限");
        String action = choice(input, "action", "ADD", "REMOVE");
        if (!(input.get("userIds") instanceof List<?> rawList) || rawList.isEmpty() || rawList.size() > 100) {
            throw bad("成员列表数量需在 1 至 100 之间");
        }
        String reason = str(input, "reason", 500, false);
        List<Map<String,Object>> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int affected = 0;
        for (Object raw : rawList) {
            String submitted = raw instanceof String value ? value.strip() : "";
            if (!(raw instanceof String) || submitted.isEmpty()) {
                items.add(Map.of("id", submitted, "success", false, "message", "成员 ID 必须为非空 UUID"));
                continue;
            }
            if (!seen.add(submitted)) {
                items.add(Map.of("id", submitted, "success", false, "message", "成员 ID 重复"));
                continue;
            }
            String userId;
            try { userId = identifier(submitted, "id"); }
            catch (ApiProblem problem) {
                items.add(Map.of("id", submitted, "success", false, "message", problem.getMessage()));
                continue;
            }
            var user = db.find("SELECT id,role FROM app_user WHERE id=? AND role IN ('TEACHER','STUDENT') AND status<>'DELETED'", userId);
            if (user.isEmpty()) {
                items.add(Map.of("id", userId, "success", false, "message", "账号不存在或已删除"));
                continue;
            }
            if (teacher && !"STUDENT".equals(user.get().get("role"))) {
                throw forbidden("教师仅可调整学生成员");
            }
            boolean member=db.find("SELECT id FROM class_membership WHERE class_id=? AND user_id=? AND state='ACTIVE'",classId,userId).isPresent();
            if ("ADD".equals(action)) {
                if (member) {
                    items.add(Map.of("id", userId, "success", false, "message", "账号已是当前班级成员"));
                    continue;
                }
                db.run("""
                    INSERT INTO class_membership(id,class_id,user_id,state,join_source)
                    VALUES(?,?,?,'ACTIVE','ADMIN')
                    ON DUPLICATE KEY UPDATE state='ACTIVE',join_source='ADMIN'
                    """, UUID.randomUUID().toString(), classId, userId);
            } else {
                if (!member) {
                    items.add(Map.of("id", userId, "success", false, "message", "账号不是当前班级成员"));
                    continue;
                }
                db.run("UPDATE class_membership SET state='REMOVED' WHERE class_id=? AND user_id=? AND state='ACTIVE'", classId, userId);
            }
            affected++;
            items.add(Map.of("id", userId, "success", true, "message", "操作成功"));
        }
        if (reason.isBlank()) reason = ("ADD".equals(action) ? "批量添加班级成员" : "批量移出班级成员") + "（成功 " + affected + " 项）";
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'CLASS',?,?,?,'SUCCESS')",
            viewer().id(), "CLASS_MEMBERS_UPDATE", classId, reason, classId);
        return Map.of("affected", affected, "items", items);
    }

    /** 成员调整只提供必要候选信息，不开放全局账号管理记录。 */
    @GetMapping("/classes/{classId}/member-candidates")
    public Object memberCandidates(@PathVariable String classId, @RequestParam(defaultValue = "") String q) {
        boolean teacher = "TEACHER".equals(viewer().role());
        if (!teacher) requireSuper();
        scope.require(classId);
        String term = text(q, "搜索词", 80, false).strip();
        // 空搜索词直接返回未入班候选（最多 100 位），避免打开「加入本班」弹窗时列表为空；
        // 单个 ASCII 字符不查询，中文单字可查。
        if (term.length() == 1 && term.codePointAt(0) < 128) return List.of();
        return db.list("""
            SELECT a.id,a.account_norm AS account,a.display_name AS displayName,a.role,FALSE AS isMember
            FROM app_user a WHERE a.status<>'DELETED'
            """ + (teacher ? " AND a.role='STUDENT' " : " AND a.role IN ('TEACHER','STUDENT') ") + """
            AND NOT EXISTS (SELECT 1 FROM class_membership m WHERE m.class_id=? AND m.user_id=a.id AND m.state='ACTIVE')
            AND (LOCATE(?,a.account_norm)>0 OR LOCATE(?,a.display_name)>0)
            ORDER BY a.display_name,a.account_norm,a.id LIMIT 100
            """, classId, term, term).stream().map(row -> db.booleans(row, "isMember")).toList();
    }

    // ===== 超级管理员：操作审计（筛选 + CSV 导出） =====

    @GetMapping("/audit")
    public Object audit(@RequestParam(defaultValue = "") String action,
                        @RequestParam(defaultValue = "") String actor,
                        @RequestParam(defaultValue = "") String classId,
                        @RequestParam(defaultValue = "") String from,
                        @RequestParam(defaultValue = "") String to,
                        @RequestParam(defaultValue = "200") int limit) {
        requireSuper();
        int bounded = Math.max(1, Math.min(limit, 1000));
        return queryAudit(action, actor, classId, from, to, bounded, 0);
    }

    @GetMapping(value = "/audit/export", produces = "text/csv; charset=UTF-8")
    public ResponseEntity<byte[]> exportAudit(@RequestParam(defaultValue = "") String action,
                                              @RequestParam(defaultValue = "") String actor,
                                              @RequestParam(defaultValue = "") String classId,
                                              @RequestParam(defaultValue = "") String from,
                                              @RequestParam(defaultValue = "") String to) {
        requireSuper();
        var rows = new ArrayList<Map<String,Object>>();
        int offset = 0;
        for (;;) {
            var page = queryAudit(action, actor, classId, from, to, 1000, offset);
            rows.addAll(page);
            if (page.size() < 1000) break;
            offset += page.size();
        }
        var csv = new StringBuilder("\uFEFF");
        csv.append("时间,操作人,操作类型,目标类型,目标ID,班级,结果,原因\n");
        for (var row : rows) {
            csv.append(csvCell(row.get("created"))).append(',')
                .append(csvCell(row.get("actor"))).append(',')
                .append(csvCell(row.get("action"))).append(',')
                .append(csvCell(row.get("targetType"))).append(',')
                .append(csvCell(row.get("target"))).append(',')
                .append(csvCell(row.get("className"))).append(',')
                .append(csvCell(row.get("result"))).append(',')
                .append(csvCell(row.get("reason"))).append('\n');
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-log.csv\"")
            .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
            .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/stats")
    public Object stats() {
        String classroom = viewer().cohort();
        long classesCount = "ADMIN".equals(viewer().role())
            ? db.count("SELECT COUNT(*) FROM school_class WHERE status='ACTIVE'")
            : db.count("""
                SELECT COUNT(*) FROM school_class c JOIN class_membership m ON m.class_id=c.id
                WHERE m.user_id=? AND m.state='ACTIVE' AND c.status='ACTIVE'
                """, viewer().id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("students", db.count("SELECT COUNT(*) " + MEMBERS + " AND a.role='STUDENT'", classroom));
        result.put("enabled", db.count("SELECT COUNT(*) " + MEMBERS + " AND a.role='STUDENT' AND a.status='ACTIVE'", classroom));
        result.put("teachers", db.count("SELECT COUNT(*) " + MEMBERS + " AND a.role='TEACHER'", classroom));
        result.put("classes", classesCount);
        result.put("materials", db.count("SELECT COUNT(*) FROM material WHERE class_id=? AND source_type='TEACHER_CLASS' AND state='ACTIVE'", classroom));
        result.put("posts", db.count("SELECT COUNT(*) FROM posts WHERE class_id=? AND state='ACTIVE'", classroom));
        result.put("comments", db.count("""
            SELECT COUNT(*) FROM comments c JOIN posts p ON c.post_id=p.id
            WHERE p.class_id=? AND p.state='ACTIVE' AND c.state='ACTIVE'
            """, classroom));
        return result;
    }

    // ===== 内部辅助方法 =====

    private String requireClassVersion(String classId, String versionId) {
        String valid = identifier(versionId, "versionId");
        db.row("""
            SELECT v.id FROM material_version v JOIN material m ON m.id=v.material_id
            WHERE v.id=? AND m.class_id=? AND m.state<>'DELETED'
            """, valid, classId);
        return valid;
    }

    private void loadActiveClassLinks(String role, Map<String, List<String>> ids, Map<String, List<String>> names) {
        for (var link : db.list("""
                SELECT m.user_id,m.class_id,c.name
                FROM class_membership m
                JOIN app_user a ON a.id=m.user_id
                JOIN school_class c ON c.id=m.class_id
                WHERE a.role=? AND a.status<>'DELETED' AND m.state='ACTIVE' AND c.status<>'DELETED'
                ORDER BY c.name,c.id
                """, role)) {
            String userId = "" + link.get("user_id");
            ids.computeIfAbsent(userId, key -> new ArrayList<>()).add("" + link.get("class_id"));
            names.computeIfAbsent(userId, key -> new ArrayList<>()).add("" + link.get("name"));
        }
    }

    private List<String> cleanIds(List<?> rawList) {
        return rawList.stream()
            .filter(Objects::nonNull)
            .map(String::valueOf)
            .map(String::strip)
            .filter(item -> !item.isEmpty())
            .distinct()
            .toList();
    }

    private void syncUserClasses(String userId, List<String> classIds) {
        List<String> editableClassIds = new ArrayList<>();
        for (String classId : classIds) {
            var classroom = db.row("SELECT id,status FROM school_class WHERE id=? AND status<>'DELETED' FOR UPDATE", identifier(classId, "classId"));
            if (!"ACTIVE".equals(classroom.get("status"))) {
                if (db.find("SELECT id FROM class_membership WHERE class_id=? AND user_id=? AND state='ACTIVE' FOR UPDATE", classId, userId).isEmpty()) {
                    throw forbidden("仅启用的班级可新增成员");
                }
                continue; // 已有禁用班关系按原样冻结，不能重新写入或恢复成员状态。
            }
            editableClassIds.add(classId);
        }
        db.run("""
            UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'
            AND class_id IN (SELECT id FROM school_class WHERE status='ACTIVE')
            """, userId);
        for (String classId : editableClassIds) {
            db.run("""
                INSERT INTO class_membership(id,class_id,user_id,state,join_source)
                VALUES(?,?,?,'ACTIVE','ADMIN')
                ON DUPLICATE KEY UPDATE state='ACTIVE',join_source='ADMIN'
                """, UUID.randomUUID().toString(), classId, userId);
        }
    }

    private void logicalDeleteUser(String userId, String auditAction, String reason) {
        db.run("UPDATE app_user SET status='DELETED' WHERE id=?", userId);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", userId);
        db.run("UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'", userId);
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
            viewer().id(), auditAction, userId, reason);
    }

    private Map<String, Object> batchOperateUsers(Map<String, Object> input, String role) {
        String action = choice(input, "action", "ENABLE", "DISABLE", "RESET_PASSWORD", "DELETE");
        if (!(input.get("ids") instanceof List<?> rawList) || rawList.isEmpty() || rawList.size() > 100) {
            throw bad("账号列表数量需在 1 至 100 之间");
        }
        String reason = str(input, "reason", 500, false);
        if (reason.isBlank()) reason = "超管批量操作：" + action;
        List<Map<String, Object>> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object raw : rawList) {
            String id = raw instanceof String value ? value.strip() : "";
            try {
                if (!(raw instanceof String) || id.isEmpty()) throw bad("账号 ID 必须为非空 UUID");
                if (!seen.add(id)) throw conflict("账号 ID 重复");
                identifier(id, "id");
                var row = db.find("SELECT id,status FROM app_user WHERE id=? AND role=? AND status<>'DELETED' FOR UPDATE", id, role);
                if (row.isEmpty()) {
                    results.add(Map.of("id", id, "success", false, "message", "账号不存在或已删除"));
                    continue;
                }
                switch (action) {
                    case "ENABLE" -> {
                        db.run("UPDATE app_user SET status='ACTIVE' WHERE id=?", id);
                        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
                            viewer().id(), "TEACHER".equals(role) ? "ADMIN_UPDATE" : "USER_RESTORE", id, reason);
                    }
                    case "DISABLE" -> {
                        db.run("UPDATE app_user SET status='DISABLED' WHERE id=?", id);
                        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", id);
                        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
                            viewer().id(), "TEACHER".equals(role) ? "ADMIN_UPDATE" : "USER_DISABLE", id, reason);
                    }
                    case "RESET_PASSWORD" -> {
                        if (!"ACTIVE".equals(row.get().get("status"))) {
                            results.add(Map.of("id", id, "success", false, "message", "已停用账号不可重置密码"));
                            continue;
                        }
                        var issued = rotateCredentials(id);
                        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
                            viewer().id(), "TEACHER".equals(role) ? "ADMIN_PASSWORD_RESET" : "USER_PASSWORD_RESET", id, reason);
                        results.add(Map.of("id", id, "success", true, "message", "操作成功", "setupToken", issued.setupToken()));
                        continue;
                    }
                    case "DELETE" -> logicalDeleteUser(id, "TEACHER".equals(role) ? "ADMIN_DELETE" : "STUDENT_DELETE", reason);
                }
                results.add(Map.of("id", id, "success", true, "message", "操作成功"));
            } catch (ApiProblem problem) {
                results.add(Map.of("id", id, "success", false, "message", problem.getMessage()));
            }
        }
        return Map.of("items", results);
    }

    private List<Map<String, Object>> queryAudit(String action, String actor, String classId, String from, String to, int limit, int offset) {
        var sql = new StringBuilder("""
            SELECT s.id,s.action,s.target_type AS targetType,s.target_id AS target,s.reason,
                s.result,s.created_at AS created,s.class_id AS classId,c.name AS className,
                a.display_name AS actor
            FROM audit s JOIN app_user a ON a.id=s.actor_id
            LEFT JOIN school_class c ON c.id=s.class_id
            WHERE 1=1
            """);
        var args = new ArrayList<Object>();
        String actionTerm = text(action, "操作类型", 48, false);
        if (!actionTerm.isEmpty()) {
            sql.append(" AND s.action=?");
            args.add(actionTerm);
        }
        String actorTerm = text(actor, "操作人", 80, false);
        if (!actorTerm.isEmpty()) {
            sql.append(" AND (LOCATE(?,a.display_name)>0 OR LOCATE(?,a.account_norm)>0)");
            args.add(actorTerm);
            args.add(actorTerm);
        }
        String classTerm = classId == null ? "" : classId.strip();
        if (!classTerm.isEmpty()) {
            sql.append(" AND s.class_id=?");
            args.add(identifier(classTerm, "classId"));
        }
        LocalDate fromDate = null;
        LocalDate toDate = null;
        if (from != null && !from.isBlank()) fromDate = parseDateFilter(from.strip(), "开始日期");
        if (to != null && !to.isBlank()) toDate = parseDateFilter(to.strip(), "结束日期");
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw bad("开始日期不能晚于结束日期");
        }
        if (fromDate != null) {
            sql.append(" AND s.created_at>=?");
            args.add(Timestamp.from(fromDate.atStartOfDay().toInstant(ZoneOffset.UTC)));
        }
        if (toDate != null) {
            sql.append(" AND s.created_at<?");
            args.add(Timestamp.from(toDate.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)));
        }
        sql.append(" ORDER BY s.id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return db.list(sql.toString(), args.toArray()).stream().map(Admin::formatTimestamps).toList();
    }

    private static LocalDate parseDateFilter(String value, String label) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            throw bad(label + "格式无效，请使用 YYYY-MM-DD");
        }
    }

    private static Map<String, Object> formatTimestamps(Map<String, Object> row) {
        row.replaceAll((key, value) -> value instanceof Timestamp time ? time.toInstant().toString() : value);
        return row;
    }

    private static String csvCell(Object raw) {
        String value = raw == null ? "" : String.valueOf(raw);
        if (!value.isEmpty() && ("=+-@\t\r".indexOf(value.charAt(0)) >= 0)) {
            value = "'" + value;
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
