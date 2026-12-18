package cn.zhishi.admin;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import static cn.zhishi.social.SocialPolicy.flag;
import cn.zhishi.common.Store;
import cn.zhishi.social.Circle;
import cn.zhishi.social.Notices;
import cn.zhishi.social.SocialPolicy;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class ClassSocial {
    private final Store db;
    private final Circle circle;
    private final SocialPolicy policy;
    private final Notices notices;

    private final cn.zhishi.moderation.SensitiveWords words;
    public ClassSocial(cn.zhishi.moderation.SensitiveWords words,Store db,Circle circle,SocialPolicy policy,Notices notices) {
        this.words=words;
        this.db=db;
        this.circle=circle;
        this.policy=policy;
        this.notices=notices;
    }

    @GetMapping("/reports")
    public Object reports() {
        return db.list("""
            SELECT r.id,CASE r.state WHEN 'PENDING' THEN 'OPEN' WHEN 'REJECTED' THEN 'DISMISSED' ELSE r.state END AS state,r.reason,r.created_at AS created,r.resolution_reason AS resolution,r.resolved_at AS resolvedAt,r.target_kind AS targetKind,
                (p.state='DELETED') AS withdrawn,
                CASE WHEN p.state<>'DELETED' OR EXISTS (SELECT 1 FROM images i WHERE i.post_id=p.id) THEN p.id ELSE NULL END AS postId,
                CASE WHEN p.state<>'DELETED' THEN COALESCE(c.text,p.text) ELSE r.content_snapshot END AS excerpt
            FROM post_reports r JOIN posts p ON p.id=r.post_id
            LEFT JOIN comments c ON c.id=r.comment_id AND c.post_id=p.id
            WHERE p.class_id=?
            ORDER BY r.state<>'PENDING',r.created_at DESC,r.id DESC LIMIT 150
            """,viewer().cohort()).stream().map(row->db.booleans(row,"withdrawn")).toList();
    }

    @PutMapping("/reports/{id}/resolve") @Transactional
    public Object resolve(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String action=choice(input,"action","HIDE","DELETE","DISMISS");
        String reason=str(input,"reason",500,true);
        var lookup=db.row("""
            SELECT p.id FROM post_reports r JOIN posts p ON p.id=r.post_id WHERE r.id=? AND p.class_id=?
            """,id,viewer().cohort());
        String post=(String)lookup.get("id");
        var report=db.row("""
            SELECT reporter_id,publisher_id,comment_id,CASE state WHEN 'PENDING' THEN 'OPEN' WHEN 'REJECTED' THEN 'DISMISSED' ELSE state END AS state,
                   resolution_reason AS resolution
            FROM post_reports WHERE id=? AND post_id=? FOR UPDATE
            """,id,post);
        // The database stores a rejected report as REJECTED; DISMISSED is the UI label only.
        String state="HIDE".equals(action) ? "HIDDEN" : "DELETE".equals(action) ? "DELETED" : "REJECTED";
        String visibleState="REJECTED".equals(state) ? "DISMISSED" : state;
        if (!"OPEN".equals(report.get("state"))) {
            if (visibleState.equals(report.get("state")) && reason.equals(report.get("resolution"))) return ok();
            throw conflict("该举报已处理");
        }
        String comment=(String)report.get("comment_id");
        if ("HIDE".equals(action)) {
            var target=db.row("""
                SELECT p.state AS postState,COALESCE(c.state,'ACTIVE') AS commentState
                FROM posts p LEFT JOIN comments c ON c.id=? AND c.post_id=p.id WHERE p.id=? AND p.class_id=? FOR UPDATE
                """,comment,post,viewer().cohort());
            if ("DELETED".equals(target.get("postState")) || "DELETED".equals(target.get("commentState"))) {
                state="DELETED";
            } else if (comment==null) {
                circle.hidePost(post,Map.of("reason",reason));
            } else {
                circle.hideComment(comment,Map.of("reason",reason));
            }
        } else if ("DELETE".equals(action)) {
            if (comment==null) circle.deletePostForModeration(post);
            else circle.deleteCommentForModeration(comment);
        }
        db.run("UPDATE post_reports SET state=?,resolution_reason=?,resolved_by=?,resolved_at=CURRENT_TIMESTAMP(3) WHERE id=?",
            "DISMISSED".equals(state) ? "REJECTED" : state,reason,viewer().id(),id);
        audit("REPORT_"+state,id,reason);
        notices.report((String)report.get("reporter_id"),id,reason);
        if ("DELETED".equals(state) && !Objects.equals(report.get("publisher_id"),report.get("reporter_id")))
            notices.report((String)report.get("publisher_id"),id,reason);
        return ok();
    }

    @GetMapping("/announcements")
    public Object announcements() {
        return db.list("""
            SELECT id,title,body,visible,created_at AS created FROM notices WHERE kind='ANNOUNCEMENT' AND class_id=?
            ORDER BY created DESC,id DESC LIMIT 150
            """,viewer().cohort()).stream().map(row->db.booleans(row,"visible")).toList();
    }

    @PostMapping("/announcements") @Transactional
    public Object publish(@RequestBody Map<String,Object> input) {
        String id=identifier(input,"id");
        var batch=words.new Batch();
        String title=batch.apply(str(input,"title",100,true));
        String body=batch.apply(str(input,"body",2000,true));
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var previous=db.find("SELECT title,body FROM notices WHERE id=? AND class_id=?",id,viewer().cohort());
        if (previous.isPresent()) {
            var announcement=previous.get();
            if (!title.equals(announcement.get("title")) || !body.equals(announcement.get("body")))
                throw conflict("公告编号已使用");
            return batch.result(Map.of("id",id));
        }
        db.run("INSERT INTO notices(id,class_id,author_id,title,body,kind) VALUES(?,?,?,?,?,'ANNOUNCEMENT')",
            id,viewer().cohort(),viewer().id(),title,body);
        audit("ANNOUNCEMENT_PUBLISH",id,"发布班级公告");
        return batch.result(Map.of("id",id));
    }

    @DeleteMapping("/announcements/{id}") @Transactional
    public Object withdraw(@PathVariable String id) {
        var announcement=db.row("SELECT visible FROM notices WHERE id=? AND class_id=? FOR UPDATE",id,viewer().cohort());
        if (Store.bool(announcement.get("visible"))) {
            db.run("UPDATE notices SET visible=FALSE WHERE id=?",id);
            audit("ANNOUNCEMENT_WITHDRAW",id,"撤回班级公告");
        }
        return ok();
    }

    @GetMapping("/settings")
    public SocialPolicy.Settings settings() { return policy.settings(); }

    @PutMapping("/settings") @Transactional
    public SocialPolicy.Settings settings(@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        String cohort=viewer().cohort();
        db.row("SELECT id FROM school_class WHERE id=? FOR UPDATE",cohort);
        var current=policy.settings();
        var settings=new SocialPolicy.Settings(flag(input,"likesEnabled"),flag(input,"commentsEnabled"),
            flag(input,"reportsEnabled"),input.containsKey("publishEnabled")?flag(input,"publishEnabled"):current.publishEnabled(),
            input.containsKey("bookmarksEnabled")?flag(input,"bookmarksEnabled"):current.bookmarksEnabled());
        if (settings.equals(current)) return settings;
        db.run("UPDATE school_class SET likes_enabled=?,comments_enabled=?,reports_enabled=?,publish_enabled=?,bookmarks_enabled=? WHERE id=?",
            settings.likesEnabled(),settings.commentsEnabled(),settings.reportsEnabled(),settings.publishEnabled(),settings.bookmarksEnabled(),cohort);
        audit("CIRCLE_SETTINGS",viewer().id(),reason);
        return settings;
    }

    private void audit(String action,String target,String reason) {
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,?,?,?,?,'SUCCESS')",viewer().id(),action,"CIRCLE",target,reason,viewer().cohort());
    }
}
