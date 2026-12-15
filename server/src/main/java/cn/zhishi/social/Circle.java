package cn.zhishi.social;

import static cn.zhishi.account.Security.digest;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.common.ApiSupport.forbidden;
import static cn.zhishi.core.Api.*;
import static cn.zhishi.social.SocialPolicy.PUBLIC_POST;
import static cn.zhishi.social.SocialPolicy.READABLE_POST;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import cn.zhishi.study.Studies;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class Circle {
    private static final String POST = """
        SELECT p.id,p.visibility,p.class_id AS classId,p.text,p.tags,CASE WHEN p.recitation_id IS NULL THEN 'STUDY' ELSE 'RECITATION' END AS kind,CASE WHEN p.state='DELETED' THEN 'WITHDRAWN' WHEN p.visibility_locked THEN 'HIDDEN' ELSE 'VISIBLE' END AS state,p.created_at AS created,p.course,p.result_card AS resultCard,
        a.display_name AS author,p.owner_id AS ownerId,COALESCE(p.recitation_id,p.study_id) AS recordId,
        %1$s AS sharedWithClass,
        (SELECT COUNT(*) FROM comments c WHERE c.post_id=p.id AND c.state='ACTIVE' AND c.visibility='PUBLIC'
          AND NOT c.visibility_locked AND (%1$s OR c.owner_id=p.owner_id)) AS commentCount,
        (SELECT COUNT(*) FROM post_reactions likes WHERE likes.kind='LIKE' AND likes.post_id=p.id) AS likeCount
        FROM posts p JOIN app_user a ON p.owner_id=a.id
        """.formatted(PUBLIC_POST);
    private final Store db;
    private final Studies studies;
    private final PostImages postImages;
    private final SocialPolicy policy;
    private final Notices notices;
    private final ClassScope scope;
    private final ZoneId zone;
    private record PostContent(String text, List<String> tags, List<String> images, String course, String resultCard) {}
    private final cn.zhishi.moderation.SensitiveWords words;
    public Circle(cn.zhishi.moderation.SensitiveWords words,Store db,Studies studies,PostImages postImages,SocialPolicy policy,Notices notices,
        @Value("${app.timezone}") String zone) {
        this.db=db; this.studies=studies; this.postImages=postImages; this.policy=policy; this.notices=notices;
        this.words=words;
        this.zone=ZoneId.of(zone);
    }

    @GetMapping("/posts") @Transactional(readOnly = true)
    public Object list(@RequestParam(defaultValue="") String tag,
        @RequestParam(defaultValue="") String date,@RequestParam(defaultValue="false") boolean mine,
        @RequestParam(defaultValue="") String course,@RequestParam(defaultValue="false") boolean bookmarked) {
        var where=new StringBuilder(" WHERE p.class_id=? ");
        var args=new ArrayList<Object>();
        args.add(viewer().cohort());
        if(mine) {
            where.append(" AND p.owner_id=? ");
            args.add(viewer().id());
        }
        if(!mine || bookmarked) {
            where.append(" AND ").append(READABLE_POST);
            args.add(viewer().id());
        }
        if(bookmarked) {
            where.append(" AND EXISTS (SELECT 1 FROM post_reactions b WHERE b.kind='BOOKMARK' AND b.post_id=p.id AND b.user_id=?) ");
            args.add(viewer().id());
        }
        if(!course.isBlank()) {
            where.append(" AND p.course=? ");
            args.add(text(course,"课程",80,true));
        }
        if(!tag.isBlank()) {
            where.append(" AND JSON_CONTAINS(p.tags,JSON_QUOTE(?)) ");
            args.add(text(tag,"标签",24,true));
        }
        if(!date.isBlank()) {
            try {
                LocalDate day=LocalDate.parse(date);
                where.append(" AND p.created_at>=? AND p.created_at<? ");
                args.add(java.sql.Timestamp.from(day.atStartOfDay(zone).toInstant()));
                args.add(java.sql.Timestamp.from(day.plusDays(1).atStartOfDay(zone).toInstant()));
            } catch (java.time.DateTimeException ex) { throw bad("日期格式无效"); }
        }
        return views(db.list(POST+where+" ORDER BY p.created_at DESC,p.id DESC LIMIT 100",args.toArray()));
    }

    @GetMapping("/posts/{id}") @Transactional(readOnly = true)
    public Map<String,Object> detail(@PathVariable String id) {
        return publicDetail(id,viewer().cohort());
    }

    private Map<String,Object> publicDetail(String id,String classId) {
        var row=db.row(POST+" WHERE p.class_id=? AND p.id=? AND "+READABLE_POST,classId,id,viewer().id());
        row.put("comments",comments(id,false,Store.bool(row.get("sharedWithClass"))));
        return view(row);
    }
    @GetMapping("/admin/posts") @Transactional(readOnly = true)
    public Object moderation() {
        return views(db.list(POST+" WHERE p.class_id=? AND p.state='ACTIVE' ORDER BY p.created_at DESC,p.id DESC LIMIT 150",
            viewer().cohort()));
    }
    @GetMapping("/admin/posts/{id}") @Transactional(readOnly = true)
    public Object moderationDetail(@PathVariable String id) {
        var row=view(db.row(POST+"""
            WHERE p.class_id=? AND p.id=? AND (
                p.state='ACTIVE'
                OR (p.state='DELETED' AND (
                    EXISTS (SELECT 1 FROM post_reports r WHERE r.post_id=p.id)
                    OR EXISTS (SELECT 1 FROM audit a WHERE a.target_id=p.id AND a.action='POST_HIDE')
                ))
            )
            """,viewer().cohort(),id));
        row.put("comments",comments(id,true,true));
        return row;
    }

    @GetMapping("/recitations/{id}/share-targets")
    @Transactional(readOnly=true)
    public List<Map<String,Object>> shareTargets(@PathVariable String id) {
        var record=shareableRecitation(id,false);
        if (recitationReason(record)!=null) return List.of();
        return targets(record,null,false);
    }

    @GetMapping("/posts/eligibility")
    public Object eligibility(@RequestParam String kind, @RequestParam String recordId,
                              @RequestParam(required=false) String classId) {
        kind=choice(Map.of("kind",kind),"kind","RECITATION","STUDY");
        String target=classId==null?ClassScope.selectedClass().orElse(null):identifier(classId,"classId");
        if (target == null) throw forbidden("请先选择班级");
        scope.require(target);
        String reason=shareReason(kind,identifier(recordId,"recordId"),target,false);
        var result=new LinkedHashMap<String,Object>();
        result.put("eligible",reason==null);
        result.put("reason",reason);
        return result;
    }

    @PostMapping("/posts") @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object create(@RequestBody Map<String,Object> input) {
        String kind=choice(input,"kind","RECITATION","STUDY");
        String record=identifier(input,"recordId");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        String target=input.containsKey("classId")
            ? identifier(input,"classId") : viewer().cohort();
        scope.require(target);
        String reason=shareReason(kind,record,target,true);
        if (reason!=null) throw conflict(reason);
        boolean clientId=input.containsKey("id");
        String id=clientId ? identifier(input,"id") : uuid();
        var batch=words.new Batch();
        PostContent content=content(input,batch);
        var legacy=List.of(content.text(),content.tags(),content.images());
        String fingerprint=digest(db.json("未分类".equals(content.course()) && content.resultCard().isEmpty()
            ? legacy : List.of(legacy,content.course(),content.resultCard())));
        if (clientId) {
            var previous=db.find("""
                SELECT class_id,request_digest,CASE WHEN state='DELETED' THEN 'WITHDRAWN' WHEN visibility_locked THEN 'HIDDEN' ELSE 'VISIBLE' END AS state FROM posts WHERE id=? AND owner_id=? AND COALESCE(recitation_id,study_id)=? AND IF(recitation_id IS NULL,'STUDY','RECITATION')=? FOR UPDATE
                """,id,viewer().id(),record,kind);
            if(previous.isPresent()) {
                var prior=previous.get();
                if (!target.equals(prior.get("class_id"))) throw conflict("成果请求编号已使用");
                var original=prior.get("request_digest");
                if(original!=null && !fingerprint.equals(original)) throw conflict("成果请求编号已使用");
                if ("HIDDEN".equals(prior.get("state"))) throw conflict("该成果已被下架");
                return batch.result(view(db.row(POST+" WHERE p.id=? AND p.owner_id=?",id,viewer().id())));
            }
        }
        var existing=db.find("""
            SELECT id FROM posts WHERE owner_id=? AND COALESCE(recitation_id,study_id)=? AND IF(recitation_id IS NULL,'STUDY','RECITATION')=? AND state='ACTIVE'
            """,viewer().id(),record,kind);
        if(existing.isPresent()) {
            var saved=db.row(POST+" WHERE p.id=? FOR UPDATE OF p",existing.get().get("id"));
            if("HIDDEN".equals(saved.get("state"))) throw conflict("该成果已被下架");
            if("VISIBLE".equals(saved.get("state"))) {
                if (!target.equals(saved.get("classId"))) throw conflict("该记录已发布到其他班级");
                if(clientId) throw conflict("该记录已有成果，请从我的成果打开并编辑");
                return batch.result(view(saved));
            }
        }
        db.run("""
            INSERT INTO posts(id,owner_id,class_id,recitation_id,study_id,text,tags,request_digest,course,result_card)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,id,viewer().id(),target,"RECITATION".equals(kind)?record:null,"STUDY".equals(kind)?record:null,content.text(),db.json(content.tags()),fingerprint,
                content.course(),content.resultCard());
        attach(id,content.images());
        return batch.result(publicDetail(id,target));
    }

    private String shareReason(String kind,String id,String target,boolean lock) {
        if ("STUDY".equals(kind)) {
            if(!Objects.equals(target,viewer().cohort())) return "请切换到目标班级再发布";
            if (db.find("SELECT id FROM school_class WHERE id=? AND status='ACTIVE' AND publish_enabled"
                    +(lock?" FOR SHARE":""),target).isEmpty()) return "本班暂未开放成果发布";
            return studies.shareReason(id,lock);
        }
        var record=shareableRecitation(id,lock);
        String reason=recitationReason(record);
        if (reason!=null) return reason;
        return target==null || targets(record,target,lock).isEmpty() ? "所选班级当前不可发布此复述" : null;
    }

    private Map<String,Object> shareableRecitation(String id,boolean lock) {
        return db.row("""
            SELECT r.id,r.state,r.body AS text,r.supplement_body,
                   m.owner_id,m.class_id,m.context_class_id,m.class_shared,m.state AS material_state,
                   (SELECT COUNT(*) FROM self_assessment a JOIN knowledge_point p ON p.id=a.knowledge_point_id
                    WHERE a.recitation_id=r.id AND p.version_id=r.version_id) AS ratingCount,
                   (SELECT COUNT(*) FROM knowledge_point p WHERE p.version_id=r.version_id) AS pointCount
            FROM recitation r JOIN material_version v ON v.id=r.version_id
            JOIN material m ON m.id=v.material_id
            WHERE r.id=? AND r.user_id=? AND r.deleted=FALSE
            """+(lock?" FOR UPDATE OF r,m":""),id,viewer().id());
    }

    private String recitationReason(Map<String,Object> row) {
        if (!"ACTIVE".equals(row.get("material_state"))) return "原材料当前不可用";
        if (!"COMPLETED".equals(row.get("state"))) return "请完成复述和知识点自评";
        if (Objects.toString(row.get("text"),"").isBlank()
                && Objects.toString(row.get("supplement_body"),"").isBlank()) return "请填写复述正文";
        if (!(row.get("ratingCount") instanceof Number ratings) || ratings.intValue()==0
            || ratings.intValue()!=((Number)row.get("pointCount")).intValue()) return "请完成全部知识点自评";
        return null;
    }

    private List<Map<String,Object>> targets(Map<String,Object> record,String target,boolean lock) {
        boolean owner=viewer().id().equals(record.get("owner_id"));
        Object sourceClass=record.get("class_id");
        if (!owner && sourceClass==null) {
            if (!Store.bool(record.get("class_shared"))) return List.of();
            sourceClass=record.get("context_class_id");
            if (sourceClass==null) return List.of();
        }
        var existing=db.find("""
            SELECT class_id,visibility_locked FROM posts WHERE recitation_id=? AND state='ACTIVE'
            """,record.get("id"));
        if (existing.isPresent()) {
            if (Store.bool(existing.get().get("visibility_locked"))) return List.of();
            Object published=existing.get().get("class_id");
            if (sourceClass!=null && !sourceClass.equals(published)) return List.of();
            sourceClass=published;
        }
        return db.list("""
            SELECT c.id,c.name FROM school_class c JOIN class_membership m ON m.class_id=c.id
            WHERE m.user_id=? AND m.state='ACTIVE' AND c.status='ACTIVE' AND c.publish_enabled
              AND (? IS NULL OR c.id=?) AND (? IS NULL OR c.id=?)
            ORDER BY c.name,c.id
            """+(lock?" FOR SHARE":""),viewer().id(),sourceClass,sourceClass,target,target);
    }

    @PutMapping("/posts/{id}") @Transactional
    public Object edit(@PathVariable String id,@RequestBody Map<String,Object> input) {
        own(id);
        if (db.count("SELECT COUNT(*) FROM post_reports WHERE post_id=? AND state='PENDING'",id)>0) {
            throw conflict("成果已有待处理举报，暂不可编辑");
        }
        var batch=words.new Batch();
        PostContent content=content(input,batch);
        db.run("UPDATE posts SET text=?,tags=?,course=COALESCE(?,course),result_card=COALESCE(?,result_card) WHERE id=?",
            content.text(),db.json(content.tags()),input.containsKey("course")?content.course():null,
            input.containsKey("resultCard")?content.resultCard():null,id);
        attach(id,content.images());
        return batch.result(detail(id));
    }

    @PutMapping("/posts/{id}/visibility") @Transactional
    public Object visibility(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String value=choice(input,"visibility","PUBLIC","PRIVATE");
        own(id);
        if("PUBLIC".equals(value) && !policy.settings().publishEnabled()) throw conflict("本班暂未开放发布");
        db.run("UPDATE posts SET visibility=? WHERE id=?",value,id);
        return ok();
    }

    @PutMapping("/posts/{id}/visibility") @Transactional
    public Object visibility(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String next=choice(input,"visibility","PUBLIC","PRIVATE");
        var row=db.row("""
            SELECT class_id AS classId,recitation_id AS recitationId,study_id AS studyId,visibility_locked
            FROM posts WHERE id=? AND owner_id=? AND class_id=? AND state='ACTIVE' FOR UPDATE
            """,id,viewer().id(),viewer().cohort());
        if (Store.bool(row.get("visibility_locked"))) throw conflict("该成果已被管理员设为非公开，需管理员恢复");
        if ("PUBLIC".equals(next)) {
            String kind=row.get("recitationId") == null ? "STUDY" : "RECITATION";
            String record=(String)(row.get("recitationId") == null ? row.get("studyId") : row.get("recitationId"));
            String reason=shareReason(kind,record,(String)row.get("classId"),true);
            if (reason != null) throw conflict(reason);
        }
        db.run("UPDATE posts SET visibility=? WHERE id=?",next,id);
        return detail(id);
    }

    @DeleteMapping("/posts/{id}") @Transactional
    public Object withdraw(@PathVariable String id) {
        db.row("SELECT id FROM posts WHERE id=? AND owner_id=? AND class_id=? FOR UPDATE",id,viewer().id(),viewer().cohort());
        db.run("UPDATE posts SET state='DELETED' WHERE id=? AND state='ACTIVE' AND NOT visibility_locked",id);
        PostImages.cleanWithdrawn(db,viewer().id());
        return ok();
    }
    private void own(String id) {
        db.row("SELECT id FROM posts WHERE id=? AND owner_id=? AND class_id=? AND state='ACTIVE' AND NOT visibility_locked FOR UPDATE",id,viewer().id(),viewer().cohort());
    }
    private PostContent content(Map<String,Object> input,cn.zhishi.moderation.SensitiveWords.Batch batch) {
        String course=batch.apply(str(input,"course",80,false));
        return new PostContent(batch.apply(str(input,"text",6000,true)),
            strings(input,"tags",8,24).stream().map(batch::apply).distinct().toList(),
            strings(input,"images",4,36).stream().map(id->identifier(id,"images")).distinct().sorted().toList(),
            course.isEmpty()?"未分类":course,batch.apply(str(input,"resultCard",120,false)));
    }
    private void attach(String post,List<String> images) {
        for(String image:images) {
            db.row("SELECT id FROM images WHERE id=? AND owner_id=? AND scan_state IN ('CLEAN','BLURRED') AND (post_id IS NULL OR post_id=?) FOR UPDATE",
                image,viewer().id(),post);
            db.run("UPDATE images SET post_id=? WHERE id=?",post,image);
        }
        for(var old:db.list("SELECT id FROM images WHERE post_id=?",post)) {
            if(!images.contains(old.get("id"))) {
                if (db.count("SELECT COUNT(*) FROM post_reports WHERE post_id=?",post)>0)
                    throw conflict("成果已有举报，图片保留供审核，暂不可移除");
                db.run("DELETE FROM images WHERE id=?",old.get("id"));
            }
        }
    }
    private Map<String,Object> view(Map<String,Object> row) {
        return views(List.of(row)).getFirst();
    }
    private List<Map<String,Object>> views(List<Map<String,Object>> posts) {
        if (posts.isEmpty()) return posts;
        Object[] ids=posts.stream().map(row->row.get("id")).toArray();
        String bind=String.join(",",Collections.nCopies(ids.length,"?"));
        var images=new HashMap<Object,List<Object>>();
        for (var image : db.list("SELECT id,post_id FROM images WHERE scan_state IN ('CLEAN','BLURRED') AND post_id IN ("+bind+") ORDER BY id",ids)) {
            images.computeIfAbsent(image.get("post_id"),key->new ArrayList<>()).add(image.get("id"));
        }
        var liked=marks("LIKE",bind,ids);
        var saved=marks("BOOKMARK",bind,ids);
        for (var row : posts) {
            row.remove("sharedWithClass");
            db.decode(row,"tags");
            boolean mine=viewer().id().equals(row.remove("ownerId"));
            row.put("mine",mine);
            if(!mine) row.remove("recordId");
            row.put("images",images.getOrDefault(row.get("id"),List.of()));
            row.put("liked",liked.contains(row.get("id")));
            row.put("saved",saved.contains(row.get("id")));
        }
        return posts;
    }

    private Set<Object> marks(String table,String bind,Object[] ids) {
        var args=new ArrayList<>(Arrays.asList(ids));
        args.add(viewer().id());
        var result=new HashSet<>();
        for(var row : db.list("SELECT post_id FROM post_reactions WHERE kind='"+table+"' AND post_id IN ("+bind+") AND user_id=?",args.toArray())) {
            result.add(row.get("post_id"));
        }
        return result;
    }

    private Object comments(String post,boolean includeHidden,boolean shared) {
        boolean staff=Set.of("ADMIN","TEACHER").contains(viewer().role());
        var parentFilter=shared || staff ? "" : " AND parent.owner_id=c.owner_id";
        var visible=includeHidden ? "" : " AND c.state='ACTIVE' AND ((c.visibility='PUBLIC' AND NOT c.visibility_locked) OR c.owner_id=?)";
        if (!shared && !staff) visible+=" AND c.owner_id=(SELECT p.owner_id FROM posts p WHERE p.id=c.post_id)";
        var args=new ArrayList<Object>();
        args.add(post);
        if(!includeHidden) args.add(viewer().id());
        var rows=db.list("""
            SELECT c.id,c.text,c.created_at AS created,CASE WHEN c.state='DELETED' THEN 'WITHDRAWN' WHEN c.visibility_locked THEN 'HIDDEN' ELSE 'VISIBLE' END AS state,c.visibility,a.display_name AS author,parent.id AS replyTo,replyAuthor.display_name AS replyAuthor,
                c.owner_id AS ownerId
            FROM comments c JOIN app_user a ON a.id=c.owner_id
            LEFT JOIN comments parent ON parent.id=c.reply_to_id AND parent.post_id=c.post_id AND parent.state='ACTIVE' AND parent.visibility='PUBLIC' AND NOT parent.visibility_locked %s
            LEFT JOIN app_user replyAuthor ON replyAuthor.id=parent.owner_id
            WHERE c.post_id=?
            """.formatted(parentFilter)+visible+" ORDER BY c.created_at,c.id LIMIT 150",args.toArray());
        for (var row : rows) row.put("mine",viewer().id().equals(row.remove("ownerId")));
        return rows;
    }

    @PostMapping("/posts/{id}/comments") @Transactional
    public Object comment(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String recipient=(String)policy.lockVisible(id).get("owner_id");
        String comment=identifier(input,"id");
        var batch=words.new Batch();
        String text=batch.apply(str(input,"text",1000,true));
        String reply=SocialPolicy.optionalId(input,"replyTo");
        var previous=db.find("SELECT owner_id,post_id,text,reply_to_id FROM comments WHERE id=?",comment);
        if(previous.isPresent()) {
            var saved=previous.get();
            if(!viewer().id().equals(saved.get("owner_id")) || !id.equals(saved.get("post_id"))
                || !text.equals(saved.get("text")) || !Objects.equals(reply,saved.get("reply_to_id")))
                throw conflict("评论请求编号冲突");
            return batch.result(detail(id));
        }
        if(!policy.settings().commentsEnabled()) throw conflict("本班暂未开放评论");
        if(reply!=null) {
            recipient=(String)db.row("SELECT owner_id FROM comments WHERE id=? AND post_id=? AND (state='ACTIVE' AND visibility='PUBLIC')",reply,id)
                .get("owner_id");
        }
        db.run("INSERT INTO comments(id,post_id,owner_id,text,reply_to_id) VALUES(?,?,?,?,?)",comment,id,viewer().id(),text,reply);
        notices.comment(recipient,id,comment,reply!=null);
        return batch.result(detail(id));
    }

    @PutMapping("/comments/{id}/visibility") @Transactional
    public Object commentVisibility(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String next=choice(input,"visibility","PUBLIC","PRIVATE");
        var row=db.row("""
            SELECT c.post_id AS postId,c.visibility_locked AS locked FROM comments c
            JOIN posts p ON p.id=c.post_id
            WHERE c.id=? AND c.owner_id=? AND p.class_id=? AND c.state='ACTIVE' AND p.state='ACTIVE' FOR UPDATE
            """,id,viewer().id(),viewer().cohort());
        if (Store.bool(row.get("locked"))) throw conflict("该评论已被管理员设为非公开，需管理员恢复");
        db.run("UPDATE comments SET visibility=? WHERE id=?",next,id);
        return detail((String)row.get("postId"));
    }

    @DeleteMapping("/comments/{id}") @Transactional
    public Object withdrawComment(@PathVariable String id) {
        var row=db.row("""
            SELECT c.post_id AS postId FROM comments c JOIN posts p ON p.id=c.post_id
            WHERE c.id=? AND c.owner_id=? AND p.class_id=? AND c.state='ACTIVE' AND p.state='ACTIVE' FOR UPDATE
            """,id,viewer().id(),viewer().cohort());
        if (db.count("SELECT COUNT(*) FROM post_reports WHERE comment_id=? AND state='PENDING'",id)>0)
            throw conflict("评论已有待处理举报，暂不可删除");
        db.run("UPDATE comments SET state='DELETED' WHERE id=? AND state='ACTIVE'",id);
        return detail((String)row.get("postId"));
    }

    /** Soft-delete a moderated post while preserving reports and notices for review. */
    @Transactional
    public void deletePostForModeration(String id) {
        db.row("SELECT id FROM posts WHERE id=? AND class_id=? FOR UPDATE",id,viewer().cohort());
        db.run("UPDATE posts SET state='DELETED' WHERE id=? AND state<>'DELETED'",id);
        db.run("UPDATE comments SET state='DELETED' WHERE post_id=? AND state<>'DELETED'",id);
        db.run("DELETE FROM post_reactions WHERE post_id=?",id);
        db.run("DELETE FROM images WHERE post_id=?",id);
    }

    /** Soft-delete a moderated comment and all of its replies. */
    @Transactional
    public void deleteCommentForModeration(String id) {
        var post=db.row("SELECT post_id FROM comments WHERE id=?",id).get("post_id");
        db.row("SELECT id FROM posts WHERE id=? AND class_id=? FOR UPDATE",post,viewer().cohort());
        db.run("UPDATE comments SET state='DELETED' WHERE (id=? OR reply_to_id=?) AND state<>'DELETED'",id,id);
    }

    @PostMapping("/admin/posts/{id}/hide") @Transactional
    public Object hidePost(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        var row=db.row("""
            SELECT owner_id AS ownerId,CASE WHEN state='DELETED' THEN 'WITHDRAWN' WHEN visibility_locked THEN 'HIDDEN' ELSE 'VISIBLE' END AS state
            FROM posts WHERE id=? AND class_id=? AND state='ACTIVE' AND (visibility='PUBLIC' OR visibility_locked) FOR UPDATE
            """,id,viewer().cohort());
        if ("HIDDEN".equals(row.get("state"))) return ok();
        db.run("UPDATE posts SET visibility='PRIVATE',visibility_locked=TRUE,moderated_by=?,moderation_reason=? WHERE id=?",viewer().id(),reason,id);
        db.run("INSERT INTO notices(id,recipient_id,kind,title,body) SELECT ?,owner_id,'MODERATION','你的成果已下架',? FROM posts WHERE id=?",uuid(),reason,id);
        audit("POST_HIDE",id,reason);
        notices.moderation((String)row.get("ownerId"),id,null,reason);
        return ok();
    }
    @PostMapping("/admin/posts/{id}/restore") @Transactional
    public Object restorePost(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        var row=db.row("""
            SELECT p.state,p.visibility_locked AS locked,sc.publish_enabled AS publishEnabled FROM posts p
            JOIN school_class sc ON sc.id=p.class_id
            WHERE p.id=? AND p.class_id=? AND p.state='ACTIVE' FOR UPDATE
            """,id,viewer().cohort());
        if (!Store.bool(row.get("locked"))) throw conflict("该成果未被管理员设为非公开");
        if (!Store.bool(row.get("publishEnabled"))) throw conflict("班级已关闭公开发布");
        db.run("""
            UPDATE posts SET visibility='PUBLIC',visibility_locked=FALSE,moderated_by=NULL,moderation_reason=NULL
            WHERE id=?
            """,id);
        audit("POST_RESTORE",id,reason);
        return ok();
    }
    @PostMapping("/admin/comments/{id}/hide") @Transactional
    public Object hideComment(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        var post=db.row("SELECT post_id FROM comments WHERE id=?",id).get("post_id");
        db.row("SELECT id FROM posts WHERE id=? AND class_id=? AND state='ACTIVE' FOR UPDATE",post,viewer().cohort());
        var row=db.row("""
            SELECT owner_id AS ownerId,CASE WHEN state='DELETED' THEN 'WITHDRAWN' WHEN visibility_locked THEN 'HIDDEN' ELSE 'VISIBLE' END AS state
            FROM comments WHERE id=? AND post_id=? AND (visibility='PUBLIC' OR visibility_locked) FOR UPDATE
            """,id,post);
        if ("HIDDEN".equals(row.get("state"))) return ok();
        if (!"VISIBLE".equals(row.get("state"))) throw missing();
        db.run("UPDATE comments SET visibility='PRIVATE',visibility_locked=TRUE,moderated_by=?,moderation_reason=? WHERE id=?",viewer().id(),reason,id);
        db.run("INSERT INTO notices(id,recipient_id,kind,title,body) SELECT ?,owner_id,'MODERATION','你的评论已下架',? FROM comments WHERE id=?",uuid(),reason,id);
        audit("COMMENT_HIDE",id,reason);
        notices.moderation((String)row.get("ownerId"),(String)post,id,reason);
        return ok();
    }
    @PostMapping("/admin/comments/{id}/restore") @Transactional
    public Object restoreComment(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String reason=str(input,"reason",500,true);
        var row=db.row("""
            SELECT c.visibility_locked AS locked,sc.publish_enabled AS publishEnabled
            FROM comments c JOIN posts p ON p.id=c.post_id JOIN school_class sc ON sc.id=p.class_id
            WHERE c.id=? AND p.class_id=? AND c.state='ACTIVE' AND p.state='ACTIVE' FOR UPDATE
            """,id,viewer().cohort());
        if (!Store.bool(row.get("locked"))) throw conflict("该评论未被管理员设为非公开");
        if (!Store.bool(row.get("publishEnabled"))) throw conflict("班级已关闭公开发布");
        db.run("""
            UPDATE comments SET visibility='PUBLIC',visibility_locked=FALSE,moderated_by=NULL,moderation_reason=NULL
            WHERE id=?
            """,id);
        audit("COMMENT_RESTORE",id,reason);
        return ok();
    }
    private void audit(String action,String target,String reason) {
        String type=action.startsWith("COMMENT") ? "COMMENT" : "POST";
        db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,?,?,?,?,'SUCCESS')",viewer().id(),action,type,target,reason,viewer().cohort());
    }

    @PostMapping("/images")
    public Object upload(@RequestParam("file") MultipartFile file) {
        return postImages.save(viewer().id(),PostImages.read(file));
    }

    @GetMapping("/images/{id}")
    public ResponseEntity<byte[]> image(@PathVariable String id) {
        var image=db.row("""
            SELECT i.mime,i.data FROM images i LEFT JOIN posts p ON p.id=i.post_id
            WHERE i.id=? AND i.scan_state IN ('CLEAN','BLURRED') AND (
                (i.post_id IS NULL AND i.owner_id=?)
                OR (
                    p.owner_id=i.owner_id AND p.class_id=?
                    AND (
                        %s
                        OR (? IN ('ADMIN','TEACHER') AND (
                            p.state='ACTIVE'
                            OR (p.state='DELETED' AND (
                                EXISTS (SELECT 1 FROM audit a WHERE a.target_id=p.id AND a.action='POST_HIDE')
                                OR EXISTS (SELECT 1 FROM post_reports r WHERE r.post_id=p.id)
                            ))
                        ))
                    )
                )
            )
            """.formatted(READABLE_POST),id,viewer().id(),viewer().cohort(),viewer().id(),viewer().role());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType((String)image.get("mime"))).body((byte[])image.get("data"));
    }
}
