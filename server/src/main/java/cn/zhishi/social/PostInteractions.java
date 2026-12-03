package cn.zhishi.social;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import static cn.zhishi.social.SocialPolicy.*;
import cn.zhishi.common.Store;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class PostInteractions {
    private final Store db;
    private final SocialPolicy policy;

    public PostInteractions(Store db,SocialPolicy policy) {
        this.db=db;
        this.policy=policy;
    }

    @GetMapping("/circle/settings")
    public SocialPolicy.Settings settings() { return policy.settings(); }

    @GetMapping("/posts/courses")
    public Object courses() {
        return db.list("SELECT DISTINCT course FROM posts WHERE cohort=? AND state='VISIBLE' ORDER BY course",viewer().cohort())
            .stream().map(row->row.get("course")).toList();
    }

    @PutMapping("/posts/{id}/likes") @Transactional
    public Object like(@PathVariable String id,@RequestBody Map<String,Object> input) {
        boolean enabled=flag(input,"enabled");
        policy.lockVisible(id);
        if (enabled && !policy.settings().likesEnabled()) throw conflict("本班暂未开放点赞");
        updateMark("post_likes",id,enabled);
        return Map.of("liked",enabled,"likeCount",db.count("SELECT COUNT(*) FROM post_likes WHERE post_id=?",id));
    }

    @PutMapping("/posts/{id}/bookmark") @Transactional
    public Object bookmark(@PathVariable String id,@RequestBody Map<String,Object> input) {
        boolean enabled=flag(input,"enabled");
        policy.lockVisible(id);
        updateMark("post_bookmarks",id,enabled);
        return Map.of("saved",enabled);
    }

    private void updateMark(String table,String post,boolean enabled) {
        if (enabled) {
            db.run("INSERT INTO "+table+"(post_id,account_id) VALUES(?,?) ON DUPLICATE KEY UPDATE account_id=?",
                post,viewer().id(),viewer().id());
        } else {
            db.run("DELETE FROM "+table+" WHERE post_id=? AND account_id=?",post,viewer().id());
        }
    }

    @PostMapping("/posts/{id}/reports") @Transactional
    public Object report(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        String comment=optionalId(input,"commentId");
        policy.lockVisible(id);
        var previous=db.find("""
            SELECT id,reason,state FROM post_reports WHERE post_id=? AND reporter_id=? AND comment_id <=> ?
            """,id,viewer().id(),comment);
        if (previous.isPresent()) {
            var report=previous.get();
            if (!Objects.equals(reason,report.get("reason"))) throw conflict("该内容已有你的举报记录");
            return Map.of("id",report.get("id"),"state",report.get("state"));
        }
        if (!policy.settings().reportsEnabled()) throw conflict("本班暂未开放举报");
        if (comment!=null) {
            db.row("SELECT id FROM comments WHERE id=? AND post_id=? AND state='VISIBLE'",comment,id);
        }
        String report=uuid();
        db.run("INSERT INTO post_reports(id,reporter_id,post_id,comment_id,reason) VALUES(?,?,?,?,?)",
            report,viewer().id(),id,comment,reason);
        return Map.of("id",report,"state","OPEN");
    }
}
