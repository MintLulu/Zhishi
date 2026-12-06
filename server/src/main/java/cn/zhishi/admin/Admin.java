package cn.zhishi.admin;

import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import java.sql.Timestamp;
import java.util.*;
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
        if ("ADMIN".equals(viewer().role())) return db.list("SELECT id,name FROM school_class WHERE status='ACTIVE' ORDER BY name,id");
        return db.list("""
            SELECT c.id,c.name FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE m.user_id=? AND m.state='ACTIVE' AND EXISTS (SELECT 1 FROM app_user teacher WHERE teacher.id=m.user_id AND teacher.role='TEACHER') AND c.status='ACTIVE' ORDER BY c.name,c.id
            """,viewer().id());
    }

    @GetMapping("/classes/{classId}/members")
    public Object members(@PathVariable String classId) {
        scope.require(classId);
        return db.list("""
            SELECT a.id,a.account_norm AS account,a.display_name AS displayName,
                a.role AS role,a.status,m.joined_at AS joinedAt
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
            WHERE v.id=? AND m.class_id=? AND (m.visibility='CLASS' OR ?='TEACHER')
            """,identifier(versionId,"versionId"),classId,viewer().role());
        return Map.of("items",db.list("""
            WITH recent AS (
                SELECT a.knowledge_point_id,a.rating AS result,
                       ROW_NUMBER() OVER(PARTITION BY r.user_id,a.knowledge_point_id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM self_assessment a JOIN recitation r ON r.id=a.recitation_id
                JOIN class_membership cm ON cm.user_id=r.user_id AND cm.class_id=?
                 AND EXISTS (SELECT 1 FROM app_user learner WHERE learner.id=cm.user_id AND learner.role='STUDENT') AND cm.state='ACTIVE'
                WHERE r.version_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            )
            SELECT p.id AS knowledgePointId,p.point_text AS pointText,
                COUNT(CASE WHEN x.result='MASTERED' THEN 1 END) AS mastered,
                COUNT(CASE WHEN x.result='MISSED' THEN 1 END) AS missed,
                COUNT(CASE WHEN x.result='UNSURE' THEN 1 END) AS unsure,COUNT(x.result) AS assessed
            FROM knowledge_point p LEFT JOIN recent x ON x.knowledge_point_id=p.id AND x.rank_no=1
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
        if (!"ADMIN".equals(viewer().role())) throw forbidden("仅管理员可停用账号");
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
        if (!"ADMIN".equals(viewer().role())) throw forbidden("仅管理员可重置学生密码");
        db.row("SELECT a.id "+MEMBERS+" AND a.id=? AND a.role='STUDENT' AND a.status='ACTIVE' FOR UPDATE",
            viewer().cohort(),id);
        db.run("UPDATE app_user SET password_hash=?,must_change_password=TRUE WHERE id=?",
            passwords.encode(RESET_PASSWORD),id);
        db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",id);
        db.run("INSERT INTO audit(actor_id,action,target_id,reason,class_id,result) VALUES(?,?,?,?,?,'SUCCESS')",
            viewer().id(),"USER_PASSWORD_RESET",id,"重置为默认密码，学生下次登录须立即修改",viewer().cohort());
        return ok();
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
