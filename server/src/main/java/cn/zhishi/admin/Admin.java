package cn.zhishi.admin;

import cn.zhishi.account.AccountProvisioning;
import cn.zhishi.account.PasswordResetAuth;
import cn.zhishi.account.Tokens;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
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
        WHERE m.class_id=? AND m.state='ACTIVE'
        """;
    private static final String RESET_PASSWORD = "12345678";
    private final Store db;
    private final ClassScope scope;
    private final Materials materials;
    private final PasswordEncoder passwords;
    public Admin(Store db,ClassScope scope,Materials materials,PasswordEncoder passwords) {
        this.db=db; this.scope=scope; this.materials=materials; this.passwords=passwords;
    }

    @GetMapping("/classes")
    public Object classes() {
        if (isAdmin())
            return db.list("SELECT id,name,class_code AS joinCode FROM school_class WHERE status='ACTIVE' ORDER BY name,id");
        return db.list("""
            SELECT c.id,c.name FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE m.user_id=? AND m.state='ACTIVE' AND EXISTS (SELECT 1 FROM app_user teacher WHERE teacher.id=m.user_id AND teacher.role='TEACHER') AND c.status='ACTIVE' ORDER BY c.name,c.id
            """,viewer().id());
    }

    /** 超管专用：全部班级（含已禁用），供班级设置页管理 */
    @GetMapping("/classes/all")
    public Object allClasses() {
        requireAdmin();
        return db.list("""
            SELECT id,name,class_code AS joinCode,status,created_at AS createdAt FROM school_class ORDER BY status DESC,name,id
            """).stream().map(row->{
                row.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
                return row;
            }).toList();
    }

    @GetMapping("/classes/{classId}/members")
    public Object members(@PathVariable String classId) {
        scope.require(classId);
        return db.list("""
            SELECT a.id,a.account_norm AS account,a.display_name AS displayName,
                a.role AS role,a.status,m.joined_at AS joinedAt,a.created_at AS createdAt
            """+MEMBERS+" ORDER BY m.joined_at,a.id",classId).stream().map(row->{
                row.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
                return row;
            }).toList();
    }

    @GetMapping("/classes/{classId}/materials")
    public Object materials(@PathVariable String classId) {
        scope.require(classId);
        return materials.classroomMaterials(classId);
    }

    @GetMapping("/classes/{classId}/knowledge-point-progress")
    public Object progress(@PathVariable String classId,@RequestParam String versionId) {
        scope.require(classId);
        db.row("""
            SELECT v.id FROM material_version v JOIN material m ON m.id=v.material_id
            WHERE v.id=? AND m.class_id=? AND m.state<>'DELETED'
            """,identifier(versionId,"versionId"),classId);
        return Map.of("items",db.list("""
            WITH recent AS (
                SELECT r.id,
                       ROW_NUMBER() OVER(PARTITION BY r.user_id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM recitation r
                JOIN class_membership cm ON cm.user_id=r.user_id AND cm.class_id=?
                 AND EXISTS (SELECT 1 FROM app_user learner WHERE learner.id=cm.user_id AND learner.role='STUDENT' AND learner.status='ACTIVE') AND cm.state='ACTIVE'
                WHERE r.version_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            )
            SELECT p.id AS knowledgePointId,p.point_text AS pointText,
                COUNT(CASE WHEN a.rating='MASTERED' THEN 1 END) AS mastered,
                COUNT(CASE WHEN a.rating='MISSED' THEN 1 END) AS missed,
                COUNT(CASE WHEN a.rating='UNSURE' THEN 1 END) AS unsure,COUNT(a.rating) AS assessed
            FROM knowledge_point p LEFT JOIN self_assessment a ON a.knowledge_point_id=p.id
              AND a.recitation_id IN (SELECT id FROM recent WHERE rank_no=1)
            WHERE p.version_id=? GROUP BY p.id,p.point_text,p.position_no ORDER BY p.position_no
            """,classId,versionId,versionId));
    }

    @GetMapping("/users")
    public Object users(@RequestParam(defaultValue="") String q) {
        String term=text(q,"搜索词",80,false);
        return db.list("""
            SELECT a.id,a.account_norm AS username,a.display_name AS name,a.status='ACTIVE' AS enabled,a.created_at AS created
            """+MEMBERS+"""
             AND a.role='STUDENT' AND (LOCATE(?,a.account_norm)>0 OR LOCATE(?,a.display_name)>0 OR ?='')
             ORDER BY a.created_at DESC LIMIT 150
            """,viewer().cohort(),term,term,term).stream().map(row->db.booleans(row,"enabled")).toList();
    }

    @PutMapping("/users/{id}")
    @Transactional
    public Object toggle(@PathVariable String id,@RequestBody Map<String,Object> input) {
        if (!PasswordResetAuth.canResetClassStudent(viewer().role())) throw forbidden("无权停用该学生账号");
        if (!(input.get("enabled") instanceof Boolean enabled)) throw bad("请指定账号状态");
        String reason=str(input,"reason",500,true);
        var row=db.row("SELECT a.status "+MEMBERS+" AND a.id=? AND a.role='STUDENT' FOR UPDATE",
            viewer().cohort(),id);
        String status=enabled?"ACTIVE":"DISABLED";
        if (status.equals(row.get("status"))) return ok();
        db.run("UPDATE app_user SET status=? WHERE id=?",status,id);
        if (!enabled) db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",id);
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),enabled?"USER_RESTORE":"USER_DISABLE",id,reason,viewer().cohort());
        return ok();
    }

    @PutMapping("/users/{id}/password")
    @Transactional
    public Object resetPassword(@PathVariable String id) {
        if (!PasswordResetAuth.canResetClassStudent(viewer().role())) throw forbidden("无权重置该学生密码");
        if (PasswordResetAuth.canResetAnyAccount(viewer().role())) {
            db.row("SELECT id FROM app_user WHERE id=? AND role='STUDENT' AND status='ACTIVE' FOR UPDATE",id);
        } else {
            db.row("SELECT a.id "+MEMBERS+" AND a.id=? AND a.role='STUDENT' AND a.status='ACTIVE' FOR UPDATE",
                viewer().cohort(),id);
        }
        db.run("UPDATE app_user SET password_hash=?,must_change_password=TRUE WHERE id=?",
            passwords.encode(RESET_PASSWORD),id);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",id);
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"USER_PASSWORD_RESET",id,"重置为默认密码，学生下次登录须立即修改",viewer().cohort());
        return ok();
    }

    @PostMapping("/teachers")
    @Transactional
    public Object createTeacher(@RequestBody Map<String,Object> input) {
        if (!AccountProvisioning.canCreateTeacher(viewer().role())) throw forbidden("教师账号只能由超级管理员创建");
        return createUser("TEACHER", str(input,"account",254,true), str(input,"displayName",80,true), null);
    }

    @GetMapping("/teachers")
    public Object teachers() {
        requireAdmin();
        return db.list("""
            SELECT id,account_norm AS account,display_name AS displayName,status,created_at AS createdAt
            FROM app_user WHERE role='TEACHER' AND status<>'DELETED' ORDER BY created_at DESC LIMIT 200
            """).stream().map(row->{
                row.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
                return row;
            }).toList();
    }

    @PutMapping("/teachers/{id}")
    @Transactional
    public Object updateTeacher(@PathVariable String id,@RequestBody Map<String,Object> input) {
        requireAdmin();
        db.row("SELECT id FROM app_user WHERE id=? AND role='TEACHER' AND status<>'DELETED' FOR UPDATE",id);
        if (input.get("displayName") instanceof String) {
            db.run("UPDATE app_user SET display_name=? WHERE id=?", str(input,"displayName",80,true), id);
        }
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"TEACHER_UPDATE",id,"修改教师昵称",viewer().cohort());
        return ok();
    }

    @PutMapping("/teachers/{id}/password")
    @Transactional
    public Object resetTeacherPassword(@PathVariable String id) {
        requireAdmin();
        db.row("SELECT id FROM app_user WHERE id=? AND role='TEACHER' AND status='ACTIVE' FOR UPDATE",id);
        db.run("UPDATE app_user SET password_hash=?,must_change_password=TRUE WHERE id=?",
            passwords.encode(RESET_PASSWORD),id);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",id);
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"TEACHER_PASSWORD_RESET",id,"重置教师密码为默认密码",viewer().cohort());
        return Map.of("initialPassword", RESET_PASSWORD);
    }

    @DeleteMapping("/teachers/{id}")
    @Transactional
    public Object deleteTeacher(@PathVariable String id,@RequestBody(required=false) Map<String,Object> input) {
        requireAdmin();
        db.row("SELECT id FROM app_user WHERE id=? AND role='TEACHER' AND status<>'DELETED' FOR UPDATE",id);
        db.run("UPDATE app_user SET status='DELETED' WHERE id=?",id);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",id);
        db.run("UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'",id);
        String reason=input!=null && input.get("reason") instanceof String text ? str(input,"reason",500,false) : "删除教师账号";
        if (reason.isBlank()) reason="删除教师账号";
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"TEACHER_DELETE",id,reason,viewer().cohort());
        return ok();
    }

    @PostMapping("/students")
    @Transactional
    public Object createStudent(@RequestBody Map<String,Object> input) {
        if (!AccountProvisioning.canCreateStudent(viewer().role())) throw forbidden("无权重建学生账号");
        return createUser("STUDENT", str(input,"account",254,true), str(input,"displayName",80,true), requireClass());
    }

    @PostMapping("/students/batch")
    @Transactional
    public Object createStudents(@RequestBody Map<String,Object> input) {
        if (!AccountProvisioning.canBatchCreateStudents(viewer().role())) throw forbidden("只有超级管理员可以批量创建学生");
        if (!(input.get("items") instanceof List<?> items) || items.isEmpty() || items.size()>200) throw bad("请提供 1 至 200 条学生名单");
        String classId=requireClass();
        List<Map<String,Object>> results=new ArrayList<>();
        for (Object raw : items) {
            if (!(raw instanceof Map<?,?> row)) throw bad("名单格式无效");
            @SuppressWarnings("unchecked") Map<String,Object> item=(Map<String,Object>)row;
            try {
                results.add(createUser("STUDENT", str(item,"account",254,true), str(item,"displayName",80,true), classId));
            } catch (RuntimeException error) {
                Map<String,Object> fail=new LinkedHashMap<>();
                fail.put("account", String.valueOf(item.get("account")));
                fail.put("error", error.getMessage());
                results.add(fail);
            }
        }
        return Map.of("initialPassword", RESET_PASSWORD, "items", results);
    }

    @PutMapping("/me/password")
    @Transactional
    public Object resetOwnPassword() {
        if (!PasswordResetAuth.canResetAnyAccount(viewer().role())) throw forbidden("仅超级管理员可将自己的密码重置为默认密码");
        String id=viewer().id();
        db.run("UPDATE app_user SET password_hash=?,must_change_password=TRUE WHERE id=?",
            passwords.encode(RESET_PASSWORD),id);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",id);
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"ADMIN_PASSWORD_RESET",id,"超级管理员重置本人密码为默认密码",viewer().cohort());
        return Map.of("initialPassword", RESET_PASSWORD);
    }

    private String requireClass() {
        String classId=viewer().cohort();
        if (classId==null || classId.isBlank()) throw bad("请先选择班级");
        scope.require(classId);
        return classId;
    }

    private Map<String,Object> createUser(String role, String account, String displayName, String classId) {
        String norm=Tokens.accountNorm(account);
        var existing=db.find("SELECT id,role,status FROM app_user WHERE account_norm=?",norm);
        String id;
        if (existing.isPresent()) {
            if (!role.equals(String.valueOf(existing.get().get("role")))) throw conflict("账号已被其他角色占用："+norm);
            if ("DELETED".equals(existing.get().get("status"))) throw conflict("账号已删除，不能重建："+norm);
            id=String.valueOf(existing.get().get("id"));
        } else {
            id=uuid();
            db.run("INSERT INTO app_user(id,account_norm,display_name,password_hash,role,status,must_change_password) VALUES(?,?,?,?,?,'ACTIVE',TRUE)",
                id, norm, displayName, passwords.encode(RESET_PASSWORD), role);
        }
        if (classId!=null && db.find("SELECT id FROM class_membership WHERE class_id=? AND user_id=?",classId,id).isEmpty()) {
            db.run("INSERT INTO class_membership(id,class_id,user_id,join_source) VALUES(?,?,?,'ADMIN')", uuid(), classId, id);
        }
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(), "TEACHER".equals(role)?"TEACHER_CREATE":"STUDENT_CREATE", id,
            "创建"+("TEACHER".equals(role)?"教师":"学生")+"，初始密码 12345678", classId);
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("id", id);
        data.put("account", norm);
        data.put("displayName", displayName);
        data.put("role", role);
        data.put("initialPassword", RESET_PASSWORD);
        return data;
    }

    private boolean isAdmin() {
        return "ADMIN".equals(viewer().role());
    }

    private void requireAdmin() {
        if (!isAdmin()) throw forbidden("仅超级管理员可执行此操作");
    }

    /** 生成 8 位入班码：大写字母+数字，去掉易混淆字符（0/O、1/I/L） */
    private static String joinCode() {
        String alphabet="ABCDEFGHJKMNPQRSTUVWXYZ23456789";
        var random=new SecureRandom();
        var code=new StringBuilder(8);
        for (int i=0;i<8;i++) code.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return code.toString();
    }

    @PostMapping("/classes")
    @Transactional
    public Object createClass(@RequestBody Map<String,Object> input) {
        requireAdmin();
        String name=str(input,"name",120,true);
        String code=input.get("joinCode") instanceof String custom && !custom.isBlank()
            ? custom.strip().toUpperCase() : joinCode();
        String id=UUID.randomUUID().toString();
        try {
            db.run("INSERT INTO school_class(id,name,class_code,join_policy,status) VALUES(?,?,?,'OPEN','ACTIVE')",
                id,name,code);
        } catch (DataIntegrityViolationException e) {
            throw conflict("入班码已被使用，请换一个");
        }
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"CLASS_CREATE",id,"新增班级："+name,id);
        return Map.of("id",id,"name",name,"joinCode",code);
    }

    @PutMapping("/classes/{classId}")
    @Transactional
    public Object updateClass(@PathVariable String classId,@RequestBody Map<String,Object> input) {
        requireAdmin();
        var target=db.row("SELECT id,name,status FROM school_class WHERE id=? FOR UPDATE",classId);
        String newCode=null;
        boolean changed=false;
        if (input.get("name") instanceof String name && !name.isBlank()) {
            db.run("UPDATE school_class SET name=? WHERE id=?",str(input,"name",120,true),classId);
            changed=true;
        }
        if (input.get("joinCode") instanceof String custom && !custom.isBlank()) {
            newCode=custom.strip().toUpperCase();
            db.run("UPDATE school_class SET class_code=? WHERE id=?",newCode,classId);
            changed=true;
        }
        if (Boolean.TRUE.equals(input.get("resetJoinCode"))) {
            newCode=joinCode();
            db.run("UPDATE school_class SET class_code=? WHERE id=?",newCode,classId);
            changed=true;
        }
        if (input.get("status") instanceof String status && List.of("ACTIVE","DISABLED").contains(status)
                && !status.equals(target.get("status"))) {
            db.run("UPDATE school_class SET status=? WHERE id=?",status,classId);
            changed=true;
        }
        if (changed) {
            String reason=str(input,"reason",500,false);
            if (reason.isBlank()) reason=Boolean.TRUE.equals(input.get("resetJoinCode"))?"重置入班码，旧码立即失效":"更新班级信息";
            db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
                viewer().id(),"CLASS_UPDATE",classId,reason,classId);
        }
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",classId);
        if (newCode!=null) result.put("joinCode",newCode);
        return result;
    }

    @GetMapping("/audit")
    public Object audit() {
        return db.list("""
            SELECT s.id,s.action,s.target_id AS target,s.reason,s.created_at AS created,a.display_name AS actor FROM audit s
            JOIN app_user a ON a.id=s.actor_id WHERE s.class_id=? ORDER BY s.id DESC LIMIT 200
            """,viewer().cohort());
    }

    @GetMapping("/stats")
    public Object stats() {
        String classroom=viewer().cohort();
        return Map.of("students",db.count("SELECT COUNT(*) "+MEMBERS+" AND a.role='STUDENT'",classroom),
            "enabled",db.count("SELECT COUNT(*) "+MEMBERS+" AND a.role='STUDENT' AND a.status='ACTIVE'",classroom),
            "materials",db.count("SELECT COUNT(*) FROM material WHERE class_id=? AND source_type='TEACHER_CLASS' AND state='ACTIVE'",classroom),
            "posts",db.count("SELECT COUNT(*) FROM posts WHERE class_id=? AND state='ACTIVE' AND visibility='PUBLIC'",classroom),
            "comments",db.count("""
                SELECT COUNT(*) FROM comments c JOIN posts p ON c.post_id=p.id
                WHERE p.class_id=? AND p.state='ACTIVE' AND p.visibility='PUBLIC' AND c.state='ACTIVE' AND c.visibility='PUBLIC'
                """,classroom));
    }
}
