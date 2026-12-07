package cn.zhishi.workspace;

import static cn.zhishi.social.SocialPolicy.PUBLIC_POST;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/learning-plan")
public class LearningPlan {
    private static final String COLUMNS = """
        SELECT t.id,t.parent_id AS parentId,t.title,t.notes,IF(t.kind='PLAN','TASK',t.kind) AS kind,t.priority,COALESCE(DATE(t.due_at),t.exam_date) AS due,t.revision,t.created_at AS created,
          t.completed_at AS completedAt,t.course_id AS courseId,c.title AS course,
          t.source_kind AS sourceKind,t.source_id AS sourceId,t.source_post AS sourcePost,
          (t.completed_at IS NOT NULL) AS done,
          (SELECT r.id FROM recitation r WHERE r.user_id=t.owner_id AND r.task_id=t.id AND r.deleted=FALSE
            ORDER BY r.updated_at DESC,r.id LIMIT 1) AS recitationId,
          (SELECT s.id FROM studies s WHERE s.owner_id=t.owner_id AND s.task_id=t.id AND s.state<>'DELETED'
            ORDER BY s.updated_at DESC,s.id LIMIT 1) AS studyId
        FROM learning_tasks t LEFT JOIN library_courses c ON c.id=t.course_id
        WHERE t.owner_id=?
        """;
    private final Store db;
    private final ZoneId zone;
    public LearningPlan(Store db,@Value("${app.timezone}") String zone) {this.db=db;this.zone=ZoneId.of(zone);}

    @GetMapping public Object list() {
        return Map.of("today",LocalDate.now(zone),"tasks",db.list(COLUMNS+
            " ORDER BY t.completed_at IS NOT NULL,FIELD(t.priority,'HIGH','NORMAL','LOW'),COALESCE(t.due_at,t.exam_date) IS NULL,COALESCE(t.due_at,t.exam_date),t.created_at DESC",viewer().id())
            .stream().map(row->db.booleans(row,"done")).toList());
    }

    @PostMapping @Transactional
    public Object create(@RequestBody Map<String,Object> input) {
        String owner=viewer().id();
        String id=identifier(input,"id");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
        var replay=db.find(COLUMNS+" AND t.id=?",owner,id);
        if(replay.isPresent()) return db.booleans(replay.get(),"done");

        String parent=optionalId(input,"parentId");
        if(parent!=null) db.row("SELECT id FROM learning_tasks WHERE owner_id=? AND id=? AND kind='PLAN' AND parent_id IS NULL AND completed_at IS NULL FOR UPDATE",owner,parent);
        String course=course(input);
        String kind=choice(input,"kind","TASK","EXAM");
        if(parent!=null && !"TASK".equals(kind)) throw bad("子任务只能是待办");
        String review=optionalId(input,"reviewId");
        String comment=optionalId(input,"commentId");
        String post=optionalId(input,"postId");
        String assignment=optionalId(input,"assignmentId");
        if ((comment==null)!=(post==null) || java.util.stream.Stream.of(review,comment,assignment).filter(Objects::nonNull).count()>1)
            throw bad("学习来源无效");
        String sourceKind=review!=null?"REVIEW":comment!=null?"FEEDBACK":assignment!=null?"CLASS":null;
        String sourceId=review!=null?review:comment!=null?comment:assignment;
        if(sourceKind!=null) {
            var linked=db.find(COLUMNS+" AND t.source_kind=? AND t.source_id=?",owner,sourceKind,sourceId);
            if(linked.isPresent()) return db.booleans(linked.get(),"done");
            if(review!=null) db.row("SELECT id FROM reviews WHERE id=? AND owner_id=?",review,owner);
            else if(assignment!=null) db.row("SELECT id FROM class_assignments WHERE id=? AND class_id=? AND state='ACTIVE'",assignment,viewer().cohort());
            else db.row("""
                SELECT c.id FROM comments c JOIN posts p ON p.id=c.post_id
                WHERE c.id=? AND p.id=? AND p.class_id=? AND p.owner_id=? AND c.owner_id<>?
                  AND %s AND c.state='ACTIVE' AND c.visibility='PUBLIC' AND NOT c.visibility_locked
                """.formatted(PUBLIC_POST),comment,post,viewer().cohort(),owner,owner);
        }
        LocalDate due=date(input);
        if("EXAM".equals(kind) && due==null) throw bad("考试计划需要日期");
        db.run("""
            INSERT INTO learning_tasks(id,owner_id,parent_id,course_id,source_kind,source_id,source_post,title,notes,kind,priority,due_at,exam_date)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,id,owner,parent,course,sourceKind,sourceId,post,str(input,"title",140,true),
            str(input,"notes",1000,false),"TASK".equals(kind)?"PLAN":kind,choice(input,"priority","HIGH","NORMAL","LOW"),"EXAM".equals(kind)?null:due,"EXAM".equals(kind)?due:null);
        return item(id);
    }

    @PutMapping("/{id}") @Transactional
    public Object update(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String owner=viewer().id();
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
        var current=db.row("SELECT id,parent_id,course_id,revision,kind,completed_at FROM learning_tasks WHERE id=? AND owner_id=? FOR UPDATE",id,owner);
        if(integer(input,"revision",1,Integer.MAX_VALUE-1)!=((Number)current.get("revision")).intValue())
            throw conflict("任务已更新，请重新载入");
        if(!(input.get("done") instanceof Boolean done)) throw bad("请选择任务状态");
        if(done && db.count("SELECT COUNT(*) FROM learning_tasks WHERE parent_id=? AND completed_at IS NULL",id)>0)
            throw conflict("请先完成这个任务的子任务");
        if(!done && current.get("parent_id")!=null)
            db.run("UPDATE learning_tasks SET completed_at=NULL,revision=revision+1 WHERE id=? AND owner_id=? AND completed_at IS NOT NULL",current.get("parent_id"),owner);
        LocalDate due=date(input);
        if("EXAM".equals(current.get("kind")) && due==null) throw bad("考试计划需要日期");
        String courseId=optionalId(input,"courseId");
        if(!Objects.equals(courseId,current.get("course_id"))) courseId=course(input);
        db.run("""
            UPDATE learning_tasks SET title=?,notes=?,priority=?,due_at=?,exam_date=?,course_id=?,revision=revision+1,
              completed_at=IF(?,COALESCE(completed_at,CURRENT_TIMESTAMP(3)),NULL)
            WHERE id=? AND owner_id=?
            """,str(input,"title",140,true),str(input,"notes",1000,false),choice(input,"priority","HIGH","NORMAL","LOW"),
            "EXAM".equals(current.get("kind"))?null:due,"EXAM".equals(current.get("kind"))?due:null,courseId,done,id,owner);
        return item(id);
    }

    @DeleteMapping("/{id}") @Transactional
    public Object remove(@PathVariable String id) {
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        removeTree(id,viewer().id());
        return ok();
    }

    private void removeTree(String id,String owner) {
        var children=db.list("SELECT id FROM learning_tasks WHERE parent_id=? AND owner_id=? FOR UPDATE",id,owner);
        for (var child:children) removeTree((String)child.get("id"),owner);
        db.run("UPDATE recitation SET task_id=NULL WHERE task_id=? AND user_id=?",id,owner);
        db.run("UPDATE studies SET task_id=NULL WHERE task_id=? AND owner_id=?",id,owner);
        db.run("DELETE FROM learning_tasks WHERE id=? AND owner_id=?",id,owner);
    }

    private Map<String,Object> item(String id) { return db.booleans(db.row(COLUMNS+" AND t.id=?",viewer().id(),id),"done"); }
    private String course(Map<String,Object> input) {
        String id=optionalId(input,"courseId");
        if(id!=null) db.row("SELECT id FROM library_courses WHERE id=? AND owner_id=? AND archived=FALSE",id,viewer().id());
        return id;
    }
    private String optionalId(Map<String,Object> input,String name) {
        return str(input,name,36,false).isEmpty()?null:identifier(input,name);
    }
    private LocalDate date(Map<String,Object> input) {
        String raw=str(input,"due",10,false);
        if(raw.isEmpty()) return null;
        try {
            LocalDate date=LocalDate.parse(raw);
            if(date.getYear()<2000 || date.getYear()>2100) throw bad("截止日期超出范围");
            return date;
        } catch(DateTimeException e) {throw bad("截止日期无效");}
    }
}
