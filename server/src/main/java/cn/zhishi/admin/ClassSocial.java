package cn.zhishi.admin;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import static cn.zhishi.social.SocialPolicy.flag;
import cn.zhishi.common.Store;
import cn.zhishi.social.Circle;
import cn.zhishi.social.Notices;
import cn.zhishi.social.SocialPolicy;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class ClassSocial {
    private final Store db;
    private final Circle circle;
    private final SocialPolicy policy;
    private final Notices notices;

    public ClassSocial(Store db,Circle circle,SocialPolicy policy,Notices notices) {
        this.db=db;
        this.circle=circle;
        this.policy=policy;
        this.notices=notices;
    }

    @GetMapping("/reports")
    public Object reports() {
        return db.list("""
            SELECT r.id,r.state,r.reason,r.created,r.resolution,r.resolved_at AS resolvedAt,r.target_kind AS targetKind,
                (p.state='WITHDRAWN') AS withdrawn,
                CASE WHEN p.state<>'WITHDRAWN' OR EXISTS (SELECT 1 FROM images i WHERE i.post_id=p.id) THEN p.id ELSE NULL END AS postId,
                CASE WHEN p.state<>'WITHDRAWN' THEN COALESCE(c.text,p.text) ELSE NULL END AS excerpt
            FROM post_reports r JOIN posts p ON p.id=r.post_id
            LEFT JOIN comments c ON c.id=r.comment_id AND c.post_id=p.id
            WHERE p.cohort=?
            ORDER BY r.state<>'OPEN',r.created DESC,r.id DESC LIMIT 150
            """,viewer().cohort()).stream().map(row->db.booleans(row,"withdrawn")).toList();
    }

    @PutMapping("/reports/{id}/resolve") @Transactional
    public Object resolve(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String action=choice(input,"action","HIDE","DISMISS");
        String reason=str(input,"reason",500,true);
        var lookup=db.row("""
            SELECT p.id FROM post_reports r JOIN posts p ON p.id=r.post_id WHERE r.id=? AND p.cohort=?
            """,id,viewer().cohort());
        String post=(String)lookup.get("id");
        var locked=db.row("SELECT state FROM posts WHERE id=? AND cohort=? FOR UPDATE",post,viewer().cohort());
        var report=db.row("""
            SELECT reporter_id,comment_id,state,resolution FROM post_reports WHERE id=? AND post_id=? FOR UPDATE
            """,id,post);
        String state="HIDE".equals(action) ? "HIDDEN" : "DISMISSED";
        if (!"OPEN".equals(report.get("state"))) {
            if (state.equals(report.get("state")) && reason.equals(report.get("resolution"))) return ok();
            throw conflict("该举报已处理");
        }
        if ("HIDE".equals(action) && !"WITHDRAWN".equals(locked.get("state"))) {
            String comment=(String)report.get("comment_id");
            if (comment==null) circle.hidePost(post,Map.of("reason",reason));
            else circle.hideComment(comment,Map.of("reason",reason));
        }
        db.run("UPDATE post_reports SET state=?,resolution=?,resolved_at=CURRENT_TIMESTAMP(3) WHERE id=?",state,reason,id);
        audit("REPORT_"+state,id,reason);
        notices.report((String)report.get("reporter_id"),id);
        return ok();
    }

    @GetMapping("/announcements")
    public Object announcements() {
        return db.list("""
            SELECT id,title,body,visible,created FROM class_announcements WHERE cohort=?
            ORDER BY created DESC,id DESC LIMIT 150
            """,viewer().cohort()).stream().map(row->db.booleans(row,"visible")).toList();
    }

    @PostMapping("/announcements") @Transactional
    public Object publish(@RequestBody Map<String,Object> input) {
        String id=identifier(input,"id");
        String title=str(input,"title",100,true);
        String body=str(input,"body",2000,true);
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var previous=db.find("SELECT title,body FROM class_announcements WHERE id=? AND cohort=?",id,viewer().cohort());
        if (previous.isPresent()) {
            var announcement=previous.get();
            if (!title.equals(announcement.get("title")) || !body.equals(announcement.get("body")))
                throw conflict("公告编号已使用");
            return Map.of("id",id);
        }
        db.run("INSERT INTO class_announcements(id,cohort,author_id,title,body) VALUES(?,?,?,?,?)",
            id,viewer().cohort(),viewer().id(),title,body);
        audit("ANNOUNCEMENT_PUBLISH",id,"发布班级公告");
        return Map.of("id",id);
    }

    @DeleteMapping("/announcements/{id}") @Transactional
    public Object withdraw(@PathVariable String id) {
        var announcement=db.row("SELECT visible FROM class_announcements WHERE id=? AND cohort=? FOR UPDATE",id,viewer().cohort());
        if (Store.bool(announcement.get("visible"))) {
            db.run("UPDATE class_announcements SET visible=FALSE WHERE id=?",id);
            audit("ANNOUNCEMENT_WITHDRAW",id,"撤回班级公告");
        }
        return ok();
    }

    @GetMapping("/settings")
    public SocialPolicy.Settings settings() { return policy.settings(); }

    @PutMapping("/settings") @Transactional
    public SocialPolicy.Settings settings(@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        var settings=new SocialPolicy.Settings(flag(input,"likesEnabled"),flag(input,"commentsEnabled"),flag(input,"reportsEnabled"));
        String cohort=viewer().cohort();
        db.run("""
            INSERT INTO class_social_settings(cohort) VALUES(?) ON DUPLICATE KEY UPDATE cohort=?
            """,cohort,cohort);
        db.row("SELECT cohort FROM class_social_settings WHERE cohort=? FOR UPDATE",cohort);
        if (settings.equals(policy.settings())) return settings;
        db.run("UPDATE class_social_settings SET likes_enabled=?,comments_enabled=?,reports_enabled=? WHERE cohort=?",
            settings.likesEnabled(),settings.commentsEnabled(),settings.reportsEnabled(),cohort);
        audit("CIRCLE_SETTINGS",viewer().id(),reason);
        return settings;
    }

    private void audit(String action,String target,String reason) {
        db.run("INSERT INTO audit(actor_id,action,target,reason,cohort) VALUES(?,?,?,?,?)",viewer().id(),action,target,reason,viewer().cohort());
    }
}
