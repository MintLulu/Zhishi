package cn.zhishi.learning;

import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1")
public class Recitations {
    private static final Set<String> RESULTS=Set.of("MASTERED","MISSED","UNSURE");
    private final Store db;
    private final Materials materials;
    private final Reviews reviews;
    private final ExpressionAnalysis analysis;
    private final ClassScope scope;
    public Recitations(Store db,Materials materials,Reviews reviews,ExpressionAnalysis analysis,ClassScope scope) {
        this.db=db; this.materials=materials; this.reviews=reviews; this.analysis=analysis; this.scope=scope;
    }

    @GetMapping("/recitations")
    public Object list(@RequestParam(required=false) String classId) {
        String classroom = classId == null || classId.isBlank() ? ClassScope.currentClass() : identifier(classId,"classId");
        scope.require(classroom);
        return db.list("""
            SELECT r.id,r.mode,
                   CASE WHEN r.state='COMPLETED' THEN 'COMPLETE' WHEN r.assessment_started THEN 'ASSESS' ELSE 'DRAFT' END AS state,
                   r.updated_at AS updated,v.title,v.version_no AS version,m.class_id AS classId,v.id AS versionId
            FROM recitation r JOIN material_version v ON r.version_id=v.id JOIN material m ON m.id=v.material_id
            WHERE r.user_id=? AND r.deleted=FALSE AND m.class_id=?
            ORDER BY r.updated_at DESC LIMIT 250
            """,viewer().id(),classroom);
    }

    @GetMapping("/recitations/{id}")
    public Map<String,Object> detail(@PathVariable String id) {
        var row=db.row("""
            SELECT r.id,r.mode,r.keyword_snapshot AS keywords,r.body AS text,r.body,
                   CASE WHEN r.state='COMPLETED' THEN 'COMPLETE' WHEN r.assessment_started THEN 'ASSESS' ELSE 'DRAFT' END AS stage,
                   r.revision,r.updated_at AS updated,r.review_id AS reviewId,r.task_id AS taskId,
                   v.material_id AS materialId,v.id AS versionId,v.title,v.extracted_text AS content,
                   v.version_no AS version,r.completed_at AS completedAt
            FROM recitation r JOIN material_version v ON r.version_id=v.id
            WHERE r.id=? AND r.user_id=? AND r.deleted=FALSE
            """,id,viewer().id());
        String stage=(String)row.get("stage");
        row.put("state","COMPLETE".equals(stage)?"COMPLETED":"DRAFT");
        if ("CHALLENGE".equals(row.get("mode"))) row.remove("keywords");
        else row.put("keywords",db.listJson(row.get("keywords")));
        if ("DRAFT".equals(stage)) {
            row.remove("content");
            row.put("ratings",List.of());
        } else {
            row.put("points",materials.pointRows((String)row.get("versionId")).stream().map(p->p.get("pointText")).toList());
            row.put("ratings",assessmentRows(id).stream().map(a->a.get("result")).toList());
        }
        row.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
        return row;
    }

    @PostMapping("/recitations")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> create(@RequestBody Map<String,Object> input) {
        return createDraft(input.containsKey("id")?identifier(input,"id"):uuid(),input,
            input.containsKey("body")?str(input,"body",160000,false):"");
    }

    private Map<String,Object> createDraft(String id,Map<String,Object> input,String body) {
        String owner=viewer().id();
        String versionId=identifier(input,"versionId");
        String mode=choice(input,"mode","HINT","CHALLENGE");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
        var existing=db.find("SELECT user_id,version_id,mode,deleted FROM recitation WHERE id=? FOR UPDATE",id);
        if (existing.isPresent()) {
            var row=existing.get();
            if (!owner.equals(row.get("user_id")) || Store.bool(row.get("deleted"))) throw missing();
            if (!versionId.equals(row.get("version_id")) || !mode.equals(row.get("mode"))) throw revision();
            return detail(id);
        }
        db.row("SELECT id FROM material_version WHERE id=? FOR UPDATE",versionId);
        var version=materials.version(versionId);
        if (Store.bool(version.get("archived"))) throw missing();
        if (!"READY".equals(version.get("parseStatus")) || materials.pointRows(versionId).isEmpty()) {
            throw new ApiProblem(422,"NO_KNOWLEDGE_POINTS","版本尚未准备好复述");
        }
        String taskId=optionalId(input,"taskId");
        if (taskId!=null) db.row("SELECT id FROM learning_tasks WHERE id=? AND owner_id=?",taskId,owner);
        String reviewId=optionalId(input,"reviewId");
        if (reviewId!=null) {
            db.row("SELECT id FROM reviews WHERE id=? AND owner_id=? AND version_id=? AND state='PENDING' FOR UPDATE",reviewId,owner,versionId);
            var draft=db.find("""
                SELECT id,body AS text FROM recitation
                WHERE review_id=? AND user_id=? AND state='DRAFT' AND deleted=FALSE
                ORDER BY updated_at DESC,id DESC LIMIT 1 FOR UPDATE
                """,reviewId,owner);
            if (draft.isPresent()) {
                if (!body.isEmpty() && !body.equals(draft.get().get("text"))) throw revision();
                return detail((String)draft.get().get("id"));
            }
        }
        db.run("""
            INSERT INTO recitation(id,user_id,version_id,mode,body,keyword_snapshot,review_id,task_id)
            VALUES(?,?,?,?,?,?,?,?)
            """,id,owner,versionId,mode,body,db.json(materials.words(versionId)),reviewId,taskId);
        return detail(id);
    }

    @PutMapping("/recitations/draft")
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> legacySave(@RequestBody Map<String,Object> input) {
        String id=identifier(input,"id");
        if (db.find("SELECT id FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE",id,viewer().id()).isPresent()) {
            var fields=new LinkedHashMap<>(input);
            fields.put("body",str(input,"text",160000,false));
            return update(id,fields);
        }
        return createDraft(id,input,str(input,"text",160000,false));
    }

    @PatchMapping("/recitations/{id}")
    @Transactional
    public Map<String,Object> update(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var row=lock(id);
        String body=str(input,"body",160000,false);
        int revision=integer(input,"revision",1,Integer.MAX_VALUE-1);
        if (!"DRAFT".equals(row.get("state")) || Store.bool(row.get("assessment_started")) || revision!=((Number)row.get("revision")).intValue()) throw revision();
        db.run("UPDATE recitation SET body=?,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",body,id);
        return detail(id);
    }

    @PostMapping("/recitations/{id}/evaluate")
    @Transactional
    public Map<String,Object> evaluate(@PathVariable String id,@RequestBody(required=false) Map<String,Object> input) {
        var row=lock(id);
        if ("DRAFT".equals(row.get("state")) && !Store.bool(row.get("assessment_started"))) {
            if (input!=null && input.containsKey("revision")
                    && integer(input,"revision",1,Integer.MAX_VALUE-1)!=((Number)row.get("revision")).intValue()) throw revision();
            if (((String)row.get("body")).isBlank()) throw bad("请先填写复述");
            db.run("UPDATE recitation SET assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        }
        return detail(id);
    }

    @GetMapping("/recitations/{id}/assessments")
    public Object assessments(@PathVariable String id) {
        db.row("SELECT id FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE",id,viewer().id());
        return Map.of("items",assessmentRows(id));
    }

    private List<Map<String,Object>> assessmentRows(String id) {
        return db.list("""
            SELECT a.knowledge_point_id AS knowledgePointId,a.result FROM self_assessment a
            JOIN knowledge_point p ON p.id=a.knowledge_point_id WHERE a.recitation_id=? ORDER BY p.position_no
            """,id);
    }

    @PutMapping("/recitations/{id}/assessments")
    @Transactional
    public Object saveAssessments(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var row=lock(id);
        if (!"DRAFT".equals(row.get("state"))) throw revision();
        ensureNonBlankBody((String) row.get("body"));
        if (!(input.get("items") instanceof List<?> entries) || entries.size()>100) throw bad("自评列表无效");
        var pointIds=materials.pointRows((String)row.get("version_id")).stream().map(p->p.get("id")).toList();
        var ratings=new LinkedHashMap<String,String>();
        for (Object entry:entries) {
            if (!(entry instanceof Map<?,?> value) || !(value.get("knowledgePointId") instanceof String point)
                    || !(value.get("result") instanceof String result) || !RESULTS.contains(result)
                    || !pointIds.contains(point) || ratings.putIfAbsent(point,result)!=null) throw bad("自评知识点或结果无效");
        }
        writeAssessments(id,ratings);
        if (!Store.bool(row.get("assessment_started"))) {
            db.run("UPDATE recitation SET assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        } else {
            db.run("UPDATE recitation SET updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        }
        return Map.of("items",assessmentRows(id));
    }

    public static void ensureNonBlankBody(String body) {
        if (body == null || body.isBlank()) throw bad("请先填写复述");
    }

    private void writeAssessments(String id,Map<String,String> ratings) {
        db.run("DELETE FROM self_assessment WHERE recitation_id=?",id);
        ratings.forEach((point,result)->db.run("""
            INSERT INTO self_assessment(id,recitation_id,knowledge_point_id,result) VALUES(?,?,?,?)
            """,uuid(),id,point,result));
    }

    @PostMapping("/recitations/{id}/complete")
    @Transactional
    public Map<String,Object> complete(@PathVariable String id,@RequestBody(required=false) Map<String,Object> input) {
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var row=lock(id);
        if ("COMPLETED".equals(row.get("state"))) return detail(id);
        String versionId=(String)row.get("version_id");
        var points=materials.pointRows(versionId);
        if (((String)row.get("body")).isBlank()) throw new ApiProblem(422,"BUSINESS_RULE_VIOLATION","请先填写复述");
        if (points.isEmpty()) throw new ApiProblem(422,"NO_KNOWLEDGE_POINTS","当前版本没有知识点");
        if (input!=null && input.containsKey("ratings")) {
            var legacy=strings(input,"ratings",100,12);
            if (legacy.size()!=points.size() || !legacy.stream().allMatch(RESULTS::contains)) throw incomplete();
            var mapped=new LinkedHashMap<String,String>();
            for(int i=0;i<points.size();i++) mapped.put((String)points.get(i).get("id"),legacy.get(i));
            writeAssessments(id,mapped);
        }
        var values=assessmentRows(id);
        if (values.size()!=points.size()) throw incomplete();
        for(int i=0;i<points.size();i++) {
            if (!points.get(i).get("id").equals(values.get(i).get("knowledgePointId"))) throw incomplete();
        }
        db.run("""
            UPDATE recitation SET state='COMPLETED',completed_at=CURRENT_TIMESTAMP(3),
              assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?
            """,id);
        reviews.apply(id,versionId,(String)row.get("review_id"),
            values.stream().map(value->(String)value.get("result")).toList(),
            input!=null && Boolean.TRUE.equals(input.get("keepReview")));
        return detail(id);
    }

    @DeleteMapping("/recitations/{id}")
    @Transactional
    public Object delete(@PathVariable String id) {
        lock(id);
        db.run("UPDATE recitation SET deleted=TRUE,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        db.run("UPDATE posts SET state='WITHDRAWN' WHERE kind='RECITATION' AND record_id=? AND owner_id=? AND state='VISIBLE'",id,viewer().id());
        cn.zhishi.social.PostImages.cleanWithdrawn(db,viewer().id());
        return ok();
    }

    @GetMapping("/recitations/{id}/insight")
    public ExpressionAnalysis.Result insight(@PathVariable String id) {
        var row=db.row("""
            SELECT body AS text,keyword_snapshot AS keywords,state,assessment_started,mode
            FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE
            """,id,viewer().id());
        if ("DRAFT".equals(row.get("state")) && !Store.bool(row.get("assessment_started")))
            throw conflict("结束复述后可以查看表达体检");
        return analysis.analyze((String)row.get("text"),"CHALLENGE".equals(row.get("mode"))?List.of():db.listJson(row.get("keywords")));
    }

    @GetMapping("/weak-points")
    public Object weakPoints(@RequestParam String classId,@RequestParam(defaultValue="1") int page,
                             @RequestParam(defaultValue="20") int size) {
        scope.require(identifier(classId,"classId"));
        if (page<1 || size<1 || size>100) throw bad("分页参数无效");
        var rows=db.list("""
            WITH latest AS (
                SELECT p.id AS knowledgePointId,p.point_text AS pointText,m.id AS materialId,
                       v.title AS materialTitle,v.id AS versionId,a.result AS latestResult,
                       a.assessed_at AS lastAssessedAt,r.id AS lastRecitationId,
                       ROW_NUMBER() OVER(PARTITION BY p.id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM self_assessment a JOIN knowledge_point p ON p.id=a.knowledge_point_id
                JOIN recitation r ON r.id=a.recitation_id AND r.version_id=p.version_id
                JOIN material_version v ON v.id=p.version_id JOIN material m ON m.id=v.material_id
                WHERE r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE AND m.class_id=?
            )
            SELECT knowledgePointId,pointText,materialId,materialTitle,versionId,latestResult,lastAssessedAt,lastRecitationId
            FROM latest WHERE rank_no=1 AND latestResult IN ('MISSED','UNSURE')
            ORDER BY lastAssessedAt DESC,knowledgePointId
            """,viewer().id(),classId);
        var items=rows.stream().skip((long)(page-1)*size).limit(size).map(row->{
            row.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
            return row;
        }).toList();
        return Map.of("items",items,"page",page,"size",size,"total",rows.size());
    }

    private Map<String,Object> lock(String id) {
        return db.row("SELECT * FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE FOR UPDATE",id,viewer().id());
    }

    private String optionalId(Map<String,Object> fields,String name) {
        return fields.get(name)==null || "".equals(fields.get(name)) ? null : identifier(fields,name);
    }

    private ApiProblem revision() {
        return new ApiProblem(409,"REVISION_CONFLICT","草稿已更新，请重新载入后继续");
    }

    private ApiProblem incomplete() {
        return new ApiProblem(409,"ASSESSMENT_INCOMPLETE","请完成全部知识点自评");
    }
}
