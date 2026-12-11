package cn.zhishi.social;

import static cn.zhishi.social.SocialPolicy.PUBLIC_POST;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/notices")
public class Notices {
    private static final String VISIBLE = """
        SELECT n.id,n.kind,
          CASE n.kind WHEN 'COMMENT' THEN '你的成果收到评论'
            WHEN 'REPLY' THEN '你的评论收到回复'
            WHEN 'MODERATION' THEN CASE WHEN n.comment_id IS NULL THEN '你的成果已被下架' ELSE '你的评论已被下架' END
            ELSE '举报已处理' END AS title,
          CASE n.kind WHEN 'REPORT_RESULT' THEN
            COALESCE(NULLIF(n.body,''), CASE r.state WHEN 'HIDDEN' THEN '相关内容已下架' WHEN 'DELETED' THEN '相关内容已删除' ELSE '老师已处理该举报' END)
            WHEN 'MODERATION' THEN NULLIF(n.body,'')
          ELSE NULL END AS body,
          n.created_at AS created,n.post_id AS postId,n.comment_id AS commentId
        FROM notices n
        LEFT JOIN posts p ON p.id=n.post_id
        LEFT JOIN comments c ON c.id=n.comment_id AND c.post_id=p.id
        LEFT JOIN post_reports r ON r.id=n.report_id
        WHERE n.recipient_id=? AND (
          (n.kind='REPORT_RESULT' AND (r.reporter_id=n.recipient_id OR r.publisher_id=n.recipient_id) AND r.state<>'PENDING')
          OR (n.kind='MODERATION' AND p.class_id=?)
          OR (p.class_id=? AND %s AND c.state='ACTIVE' AND c.visibility='PUBLIC' AND NOT c.visibility_locked)
        )
        UNION ALL
        SELECT a.id,'ANNOUNCEMENT',a.title,a.body,a.created_at,NULL,NULL
        FROM notices a WHERE a.kind='ANNOUNCEMENT' AND a.class_id=? AND a.visible=TRUE
        """.formatted(PUBLIC_POST);
    private final Store db;
    public Notices(Store db) { this.db=db; }

    @GetMapping
    public Object list() {
        var rows=db.list("SELECT v.*,r.notice_id IS NOT NULL AS readFlag FROM ("+VISIBLE+"""
            ) v LEFT JOIN notice_reads r ON r.notice_id=v.id AND r.user_id=?
            ORDER BY v.created DESC,v.id DESC LIMIT 100
            """,viewer().id(),viewer().cohort(),viewer().cohort(),viewer().cohort(),viewer().id());
        for (var row : rows) {
            Object flag=row.remove("readFlag");
            row.put("read",flag instanceof Number number ? number.intValue()!=0 : Boolean.TRUE.equals(flag));
        }
        return rows;
    }

    @PutMapping("/{id}/read") @Transactional
    public Object read(@PathVariable String id) {
        db.row("SELECT v.id FROM ("+VISIBLE+") v WHERE v.id=?",
            viewer().id(),viewer().cohort(),viewer().cohort(),viewer().cohort(),id);
        String account=viewer().id();
        db.run("""
            INSERT INTO notice_reads(user_id,notice_id) VALUES(?,?)
            ON DUPLICATE KEY UPDATE notice_id=?
            """,account,id,id);
        return ok();
    }

    public void comment(String recipient,String post,String comment,boolean reply) {
        if (viewer().id().equals(recipient)) return;
        db.run("INSERT INTO notices(id,recipient_id,kind,post_id,comment_id,title,body) VALUES(?,?,?,?,?,'','')",
            uuid(),recipient,reply?"REPLY":"COMMENT",post,comment);
    }

    public void report(String recipient,String report,String reason) {
        if (recipient == null || recipient.isBlank()) return;
        db.run("""
            INSERT INTO notices(id,recipient_id,kind,report_id,title,body) VALUES(?,?,'REPORT_RESULT',?,'举报处理结果',?)
            ON DUPLICATE KEY UPDATE body=VALUES(body),title=VALUES(title)
            """,uuid(),recipient,report,reason);
    }

    public void moderation(String recipient,String post,String comment,String reason) {
        if (recipient == null || recipient.isBlank() || viewer().id().equals(recipient)) return;
        String title = comment == null ? "你的成果已被下架" : "你的评论已被下架";
        db.run("INSERT INTO notices(id,recipient_id,kind,post_id,comment_id,title,body) VALUES(?,?,'MODERATION',?,?,?,?)",
            uuid(),recipient,post,comment,title,reason == null ? "" : reason);
    }
}
