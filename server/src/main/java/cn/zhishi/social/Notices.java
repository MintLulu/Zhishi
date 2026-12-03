package cn.zhishi.social;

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
            WHEN 'REPLY' THEN '你的评论收到回复' ELSE '举报已处理' END AS title,
          CASE n.kind WHEN 'REPORT_RESULT' THEN
            CASE r.state WHEN 'HIDDEN' THEN '相关内容已下架' ELSE '老师已处理该举报' END
          ELSE NULL END AS body,
          n.created,n.post_id AS postId,n.comment_id AS commentId
        FROM social_notices n
        LEFT JOIN posts p ON p.id=n.post_id
        LEFT JOIN comments c ON c.id=n.comment_id AND c.post_id=p.id
        LEFT JOIN post_reports r ON r.id=n.report_id
        WHERE n.account_id=? AND (
          (n.kind='REPORT_RESULT' AND r.reporter_id=n.account_id AND r.state<>'OPEN')
          OR (p.cohort=? AND p.state='VISIBLE' AND c.state='VISIBLE')
        )
        UNION ALL
        SELECT a.id,'ANNOUNCEMENT',a.title,a.body,a.created,NULL,NULL
        FROM class_announcements a WHERE a.cohort=? AND a.visible=TRUE
        """;
    private final Store db;
    public Notices(Store db) { this.db=db; }

    @GetMapping
    public Object list() {
        var rows=db.list("SELECT v.*,r.notice_id IS NOT NULL AS readFlag FROM ("+VISIBLE+"""
            ) v LEFT JOIN notice_reads r ON r.notice_id=v.id AND r.account_id=?
            ORDER BY v.created DESC,v.id DESC LIMIT 100
            """,viewer().id(),viewer().cohort(),viewer().cohort(),viewer().id());
        for (var row : rows) {
            Object flag=row.remove("readFlag");
            row.put("read",flag instanceof Number number ? number.intValue()!=0 : Boolean.TRUE.equals(flag));
        }
        return rows;
    }

    @PutMapping("/{id}/read") @Transactional
    public Object read(@PathVariable String id) {
        db.row("SELECT v.id FROM ("+VISIBLE+") v WHERE v.id=?",
            viewer().id(),viewer().cohort(),viewer().cohort(),id);
        String account=viewer().id();
        db.run("""
            INSERT INTO notice_reads(account_id,notice_id) VALUES(?,?)
            ON DUPLICATE KEY UPDATE notice_id=?
            """,account,id,id);
        return ok();
    }

    public void comment(String recipient,String post,String comment,boolean reply) {
        if (viewer().id().equals(recipient)) return;
        db.run("INSERT INTO social_notices(id,account_id,kind,post_id,comment_id) VALUES(?,?,?,?,?)",
            uuid(),recipient,reply?"REPLY":"COMMENT",post,comment);
    }

    public void report(String recipient,String report) {
        db.run("INSERT INTO social_notices(id,account_id,kind,report_id) VALUES(?,?,'REPORT_RESULT',?)",
            uuid(),recipient,report);
    }
}
