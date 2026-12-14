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
        return db.list("SELECT DISTINCT p.course FROM posts p WHERE p.class_id=? AND "+READABLE_POST+" ORDER BY p.course",viewer().cohort(),viewer().id())
            .stream().map(row->row.get("course")).toList();
    }

    @PutMapping("/posts/{id}/likes") @Transactional
    public Object like(@PathVariable String id,@RequestBody Map<String,Object> input) {
        boolean enabled=flag(input,"enabled");
        policy.lockVisible(id);
        if (enabled && !policy.settings().likesEnabled()) throw conflict("本班暂未开放点赞");
        updateMark("LIKE",id,enabled);
        return Map.of("liked",enabled,"likeCount",db.count("SELECT COUNT(*) FROM post_reactions WHERE kind='LIKE' AND post_id=?",id));
    }

    @PutMapping("/posts/{id}/bookmark") @Transactional
    public Object bookmark(@PathVariable String id,@RequestBody Map<String,Object> input) {
        boolean enabled=flag(input,"enabled");
        policy.lockVisible(id);
        if(enabled && !policy.settings().bookmarksEnabled()) throw conflict("本班暂未开放收藏");
        updateMark("BOOKMARK",id,enabled);
        return Map.of("saved",enabled);
    }

    private void updateMark(String table,String post,boolean enabled) {
        if (enabled) {
            db.run("INSERT INTO post_reactions(post_id,user_id,kind) VALUES(?,?,?) ON DUPLICATE KEY UPDATE user_id=user_id",
                post,viewer().id(),table);
        } else {
            db.run("DELETE FROM post_reactions WHERE post_id=? AND user_id=? AND kind=?",post,viewer().id(),table);
        }
    }

    @PostMapping("/posts/{id}/reports") @Transactional
    public Object report(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        String comment=optionalId(input,"commentId");
        policy.lockVisible(id);
        var previous=db.find("""
            SELECT id,reason,CASE state WHEN 'PENDING' THEN 'OPEN' WHEN 'REJECTED' THEN 'DISMISSED' ELSE state END AS state FROM post_reports WHERE post_id=? AND reporter_id=? AND comment_id <=> ?
            """,id,viewer().id(),comment);
        if (previous.isPresent()) {
            var report=previous.get();
            if (!Objects.equals(reason,report.get("reason"))) throw conflict("该内容已有你的举报记录");
            return Map.of("id",report.get("id"),"state",report.get("state"));
        }
        if (!policy.settings().reportsEnabled()) throw conflict("本班暂未开放举报");
        if (comment!=null) {
            db.row("SELECT id FROM comments WHERE id=? AND post_id=? AND (state='ACTIVE' AND visibility='PUBLIC')",comment,id);
        }
        String report=uuid();
        db.run("INSERT INTO post_reports(id,reporter_id,post_id,comment_id,reason,publisher_id,content_snapshot,target_created_at) SELECT ?,?,?,?,?,owner_id,text,created_at FROM "+(comment==null?"posts":"comments")+" WHERE id=?",
            report,viewer().id(),id,comment,reason,comment==null?id:comment);
        return Map.of("id",report,"state","OPEN");
    }
}
