package cn.zhishi.workspace;

import static cn.zhishi.account.Security.*;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/settings")
public class Preferences {
    private final Store db;
    public Preferences(Store db){this.db=db;}
    public record Settings(String theme,String fontSize,String avatar,int focusGoal,int reviewGoal,boolean reminders){}
    @GetMapping public Settings get() {
        return db.find("""
            SELECT theme,font_size,avatar,focus_goal,review_goal,reminders FROM learner_preferences WHERE owner_id=?
            """,viewer().id()).map(row->new Settings((String)row.get("theme"),(String)row.get("font_size"),
            (String)row.get("avatar"),((Number)row.get("focus_goal")).intValue(),((Number)row.get("review_goal")).intValue(),
            Store.bool(row.get("reminders")))).orElse(new Settings("SYSTEM","NORMAL","INITIAL",25,3,true));
    }
    @PutMapping @Transactional
    public Settings update(@RequestBody Map<String,Object> input) {
        String theme=choice(input,"theme","SYSTEM","LIGHT","DARK");
        String font=choice(input,"fontSize","NORMAL","LARGE");
        String avatar=choice(input,"avatar","INITIAL","BOOK","STAR","LEAF");
        int focus=integer(input,"focusGoal",1,240);
        int review=integer(input,"reviewGoal",1,100);
        if(!(input.get("reminders") instanceof Boolean reminders)) throw bad("提醒选项无效");
        db.run("""
            INSERT INTO learner_preferences(owner_id,theme,font_size,avatar,focus_goal,review_goal,reminders)
            VALUES(?,?,?,?,?,?,?) AS incoming
            ON DUPLICATE KEY UPDATE theme=incoming.theme,font_size=incoming.font_size,avatar=incoming.avatar,
              focus_goal=incoming.focus_goal,review_goal=incoming.review_goal,reminders=incoming.reminders
            """,viewer().id(),theme,font,avatar,focus,review,reminders);
        return get();
    }
    @DeleteMapping("/sessions") @Transactional
    public Object revokeOtherSessions() {
        var current = cn.zhishi.account.AuthController.current();
        if (current.sessionId() == null || current.sessionId().isBlank()) throw cn.zhishi.common.ApiSupport.unauthenticated("UNAUTHENTICATED", "请先登录");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",current.id());
        if (db.find("SELECT id FROM auth_session WHERE id=? AND user_id=? AND revoked=FALSE AND access_expires>CURRENT_TIMESTAMP(3) FOR UPDATE",
                current.sessionId(), current.id()).isEmpty())
            throw cn.zhishi.common.ApiSupport.unauthenticated("UNAUTHENTICATED", "请先登录");
        return Map.of("revoked",db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=? AND id<>? AND revoked=FALSE",current.id(),current.sessionId()));
    }
    @GetMapping("/export") @Transactional(readOnly=true)
    public Object export() {
        String owner=viewer().id();
        var recitations=db.list("""
            SELECT id,body AS text,version_id,mode,supplement_body AS supplementBody,
                   f3_flow AS flow,challenge_sealed AS challengeSealed,
                   CASE WHEN state='COMPLETED' THEN 'COMPLETE' WHEN assessment_started THEN 'ASSESS' ELSE 'DRAFT' END AS state
            FROM recitation WHERE user_id=? AND deleted=FALSE
            """,owner).stream().map(row->db.booleans(row,"challengeSealed")).toList();
        if (!recitations.isEmpty()) {
            Object[] ids=recitations.stream().map(r->r.get("id")).toArray();
            String bind=String.join(",",Collections.nCopies(ids.length,"?"));
            var byRecitation=new HashMap<String,List<String>>();
            for (var a : db.list("""
                SELECT a.recitation_id,a.rating AS result FROM self_assessment a
                JOIN knowledge_point p ON p.id=a.knowledge_point_id
                WHERE a.recitation_id IN ("""+bind+") ORDER BY p.position_no",ids)) {
                byRecitation.computeIfAbsent((String)a.get("recitation_id"),k->new ArrayList<>()).add((String)a.get("result"));
            }
            for (var r : recitations) r.put("ratings",byRecitation.getOrDefault((String)r.get("id"),List.of()));
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("chapters",db.list("SELECT h.id,h.course_id,h.title,h.archived FROM library_chapters h JOIN library_courses c ON c.id=h.course_id WHERE c.owner_id=?",owner));
        result.put("reviewHistory",db.list("SELECT h.review_id,h.action,h.rating,h.created_at,h.due FROM review_history h JOIN reviews r ON h.review_id=r.id WHERE r.owner_id=?",owner));
        result.put("posts",db.list("SELECT id,text,visibility,created_at FROM posts WHERE owner_id=? AND state='ACTIVE'",owner));
        result.putAll(Map.of("settings",get(),
            "plan",db.list("SELECT id,parent_id,title,notes,priority,COALESCE(DATE(due_at),exam_date) AS due,completed_at FROM learning_tasks WHERE owner_id=?",owner),
            "recitations",recitations,
            "studies",db.list("SELECT id,mode,goal,confirmed_ms,summary,ended_at FROM studies WHERE owner_id=? AND state<>'DELETED'",owner),
            "reviews",db.list("SELECT r.id,kp.version_id,kp.position_no-1 AS point_idx,r.rating,r.due,r.state,r.note FROM reviews r JOIN knowledge_point kp ON kp.id=r.knowledge_point_id WHERE r.owner_id=?",owner),
            "keywords",db.list("SELECT version_id AS versionId,term FROM student_keyword WHERE user_id=? ORDER BY version_id,display_order IS NULL,display_order,created_at,id",owner),
            "courses",db.list("SELECT id,title,description,archived FROM library_courses WHERE owner_id=?",owner)
                .stream().map(row->db.booleans(row,"archived")).toList(),
            "notes",db.list("""
                SELECT n.id,n.title,n.body,n.chapter_id FROM library_entries n JOIN library_chapters h ON h.id=n.chapter_id
                JOIN library_courses c ON c.id=h.course_id WHERE c.owner_id=? AND n.kind='NOTE'
                """,owner),
            "cards",db.list("""
                SELECT n.id,n.title AS question,n.body AS answer,n.chapter_id FROM library_entries n JOIN library_chapters h ON h.id=n.chapter_id
                JOIN library_courses c ON c.id=h.course_id WHERE c.owner_id=? AND n.kind='CARD'
                """,owner)));
        return result;
    }

    @GetMapping("/history")
    public Object history(@RequestParam(defaultValue="1") int page) {
        if(page<1 || page>100000) throw bad("页码无效");
        String owner=viewer().id();
        return db.list("""
            SELECT * FROM (
              SELECT id,'recitation' AS kind,completed_at AS happened,mode AS label
                FROM recitation WHERE user_id=? AND deleted=FALSE AND state='COMPLETED'
              UNION ALL
              SELECT id,'study',ended_at,CONCAT(FLOOR(confirmed_ms/60000),' 分钟')
                FROM studies WHERE owner_id=? AND state='ENDED'
              UNION ALL
              SELECT h.id,'review',h.created_at,h.rating FROM review_history h JOIN reviews r ON r.id=h.review_id
                WHERE r.owner_id=? AND h.action IN ('RECALL','PRACTICE')
              UNION ALL
              SELECT p.id,'post',p.created_at,LEFT(p.text,60) FROM posts p
                JOIN class_membership cm ON cm.class_id=p.class_id AND cm.user_id=p.owner_id AND cm.state='ACTIVE'
                JOIN school_class sc ON sc.id=p.class_id AND sc.status='ACTIVE'
                WHERE p.owner_id=? AND p.state='ACTIVE' AND NOT p.visibility_locked AND p.class_id=?
            ) entries ORDER BY happened DESC,id DESC LIMIT 21 OFFSET ?
            """,owner,owner,owner,owner,cn.zhishi.classes.ClassScope.selectedClass().orElse(null),(page-1)*20);
    }
}
