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
    static final String F3_FLOW = "F3_V02";
    static final Set<String> RESULTS=Set.of("MASTERED","MISSED","UNSURE");
    private final Store db;
    private final Materials materials;
    private final Reviews reviews;
    private final ExpressionAnalysis analysis;
    private final ClassScope scope;
    public Recitations(Store db,Materials materials,Reviews reviews,ExpressionAnalysis analysis,ClassScope scope) {
        this.db=db; this.materials=materials; this.reviews=reviews; this.analysis=analysis; this.scope=scope;
    }

    private static final int DRAFT_PAGE_SIZE=100;
    private static final String SUMMARY_ROWS="""
        SELECT r.id,r.mode,
               CASE WHEN r.state='COMPLETED' THEN 'COMPLETE' WHEN r.assessment_started THEN 'ASSESS' ELSE 'DRAFT' END AS state,
               r.updated_at AS updated,v.title,v.version_no AS version,COALESCE(m.class_id,m.context_class_id) AS classId,v.id AS versionId,r.f3_flow AS flow
        FROM recitation r JOIN material_version v ON r.version_id=v.id JOIN material m ON m.id=v.material_id
        WHERE r.user_id=? AND r.deleted=FALSE AND COALESCE(m.class_id,m.context_class_id)=?
        """;

    @GetMapping("/recitations")
    public Object list(@RequestParam(required=false) String classId) {
        String classroom=summaryClass(classId);
        return db.list(SUMMARY_ROWS+" ORDER BY r.updated_at DESC LIMIT 250",viewer().id(),classroom);
    }

    @GetMapping("/recitations/drafts")
    public Object draftSummaries(@RequestParam(required=false) String classId,
                                 @RequestParam(required=false) String cursor) {
        String classroom=summaryClass(classId);
        String query=SUMMARY_ROWS+" AND r.state='DRAFT'";
        var params=new ArrayList<Object>();
        params.add(viewer().id());
        params.add(classroom);
        if (cursor!=null) {
            var boundary=DraftCursor.parse(cursor);
            query+=" AND (r.updated_at<? OR (r.updated_at=? AND r.id<?))";
            params.add(boundary.updated());
            params.add(boundary.updated());
            params.add(boundary.id());
        }
        params.add(DRAFT_PAGE_SIZE+1);
        var rows=db.list(query+" ORDER BY r.updated_at DESC,r.id DESC LIMIT ?",params.toArray());
        var items=rows.subList(0,Math.min(rows.size(),DRAFT_PAGE_SIZE));
        var result=new LinkedHashMap<String,Object>();
        result.put("items",items);
        result.put("nextCursor",rows.size()>DRAFT_PAGE_SIZE ? DraftCursor.encode(items.getLast()) : null);
        return result;
    }

    private String summaryClass(String classId) {
        String classroom=classId==null || classId.isBlank() ? ClassScope.currentClass() : identifier(classId,"classId");
        scope.require(classroom);
        return classroom;
    }

    private record DraftCursor(Timestamp updated,String id) {
        // Match the available MySQL TIMESTAMP(3) range before binding the cursor.
        static DraftCursor parse(String cursor) {
            String[] parts=cursor.split("\\|",-1);
            if (parts.length!=2 || !parts[0].matches("[1-9][0-9]{0,12}")) throw bad("cursor 格式无效");
            long millis=Long.parseLong(parts[0]);
            if (millis<1_000L || millis>2_147_483_647_999L) throw bad("cursor 时间超出范围");
            return new DraftCursor(new Timestamp(millis),identifier(parts[1],"cursor"));
        }
        static String encode(Map<String,Object> row) {
            return ((Timestamp)row.get("updated")).getTime()+"|"+row.get("id");
        }
    }

    @GetMapping("/recitations/{id}")
    public Map<String,Object> detail(@PathVariable String id) {
        var row=db.row("""
            SELECT r.id,r.mode,r.keyword_snapshot AS keywords,r.body AS text,r.body,
                   CASE WHEN r.state='COMPLETED' THEN 'COMPLETE' WHEN r.assessment_started THEN 'ASSESS' ELSE 'DRAFT' END AS stage,
                   r.revision,r.updated_at AS updated,r.review_id AS reviewId,r.task_id AS taskId,
                   v.material_id AS materialId,v.id AS versionId,v.title,v.extracted_text AS content,COALESCE(m.class_id,m.context_class_id) AS classId,
                   v.version_no AS version,r.completed_at AS completedAt,
                   r.f3_flow AS flow,r.challenge_sealed AS challengeSealed,r.supplement_body AS supplementBody
            FROM recitation r JOIN material_version v ON r.version_id=v.id JOIN material m ON m.id=v.material_id
            WHERE r.id=? AND r.user_id=? AND r.deleted=FALSE
            """,id,viewer().id());
        String stage=(String)row.get("stage");
        if ("DRAFT".equals(stage) && Store.bool(row.get("challengeSealed"))) {
            stage = "SUPPLEMENT";
        }
        row.remove("challengeSealed");
        if (F3_FLOW.equals(row.get("flow")) && "CHALLENGE".equals(row.get("mode"))) {
            row.put("supplementBody", Objects.toString(row.get("supplementBody"), ""));
        } else {
            row.remove("supplementBody");
        }
        if (row.get("flow") == null) row.remove("flow");
        row.put("stage",stage);
        row.put("state",stage.equals("COMPLETE")?"COMPLETED":"DRAFT");
        if ("CHALLENGE".equals(row.get("mode"))) row.remove("keywords");
        else row.put("keywords",db.listJson(row.get("keywords")));
        if (stage.equals("DRAFT") || stage.equals("SUPPLEMENT")) {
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
        String flow = input.containsKey("flow") ? choice(input, "flow", F3_FLOW) : null;
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
        var existing=db.find("SELECT user_id,version_id,mode,deleted,f3_flow FROM recitation WHERE id=? FOR UPDATE",id);
        if (existing.isPresent()) {
            var row=existing.get();
            if (!owner.equals(row.get("user_id")) || Store.bool(row.get("deleted"))) throw missing();
            if (!versionId.equals(row.get("version_id")) || !mode.equals(row.get("mode"))
                    || !Objects.equals(flow, row.get("f3_flow"))) throw revision();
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
            db.row("SELECT rv.id FROM reviews rv JOIN knowledge_point kp ON kp.id=rv.knowledge_point_id WHERE rv.id=? AND rv.owner_id=? AND kp.version_id=? AND rv.state='PENDING' FOR UPDATE",reviewId,owner,versionId);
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
        var keywordSnapshot = F3_FLOW.equals(flow) && "CHALLENGE".equals(mode)
            ? List.<String>of() : materials.words(versionId);
        db.run("""
            INSERT INTO recitation(id,user_id,version_id,mode,body,keyword_snapshot,review_id,task_id,f3_flow)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,id,owner,versionId,mode,body,db.json(keywordSnapshot),reviewId,taskId,flow);
        return detail(id);
    }

    @PutMapping("/recitations/draft")
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> legacySave(@RequestBody Map<String,Object> input) {
        String id=identifier(input,"id");
        if (input.containsKey("flow")) throw revision();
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
        if (!"DRAFT".equals(row.get("state")) || Store.bool(row.get("assessment_started"))) {
            throw revision();
        }
        requireRevision(row, input);
        if (enhanced(row) && !F3_FLOW.equals(input.get("flow"))) throw revision();
        boolean sealed = Store.bool(row.get("challenge_sealed"));
        if (enhanced(row) && !sealed && !input.containsKey("body")) throw bad("请提供复述正文");
        if (sealed ? input.containsKey("body") || !input.containsKey("supplementBody")
                   : input.containsKey("supplementBody")) throw revision();
        if (sealed) {
            String text = str(input, "supplementBody", 160000, false);
            db.run("UPDATE recitation SET supplement_body=?,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",text,id);
        } else {
            String text = str(input, "body", 160000, false);
            db.run("UPDATE recitation SET body=?,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",text,id);
        }
        return detail(id);
    }

    @PostMapping("/recitations/{id}/seal-first")
    @Transactional
    public Map<String,Object> sealFirst(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var row = lock(id);
        if (!enhanced(row) || !"CHALLENGE".equals(row.get("mode")) || !"DRAFT".equals(row.get("state"))
                || Store.bool(row.get("challenge_sealed")) || Store.bool(row.get("assessment_started"))) {
            throw revision();
        }
        requireRevision(row, input);
        if (!input.containsKey("body")) throw bad("请提供复述正文");
        String body = str(input, "body", 160000, false);
        if (!(input.get("skipFirst") instanceof Boolean skip) || skip != body.isBlank()) {
            throw bad("请填写独立复述，或明确选择暂时想不起来");
        }
        var words = materials.words((String) row.get("version_id"));
        db.run("""
            UPDATE recitation SET body=?,keyword_snapshot=?,challenge_sealed=TRUE,
                revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?
            """, body, db.json(words), id);
        return detail(id);
    }

    @GetMapping("/recitations/{id}/challenge-keywords")
    public Object challengeKeywords(@PathVariable String id) {
        var row = db.row("""
            SELECT f3_flow,challenge_sealed,keyword_snapshot
            FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE
            """, id, viewer().id());
        if (!enhanced(row) || !Store.bool(row.get("challenge_sealed"))) {
            throw conflict("封存首轮后才可查看本次提示词");
        }
        return Map.of("terms", db.listJson(row.get("keyword_snapshot")));
    }

    @PostMapping("/recitations/{id}/evaluate")
    @Transactional
    public Map<String,Object> evaluate(@PathVariable String id,@RequestBody(required=false) Map<String,Object> input) {
        var row=lock(id);
        boolean enhanced = enhanced(row);
        if (enhanced) {
            if (input == null || !F3_FLOW.equals(input.get("flow"))) throw revision();
            requireRevision(row, input);
        }
        if ("DRAFT".equals(row.get("state")) && !Store.bool(row.get("assessment_started"))) {
            if (!enhanced && input != null && input.containsKey("revision")) requireRevision(row, input);
            if (enhanced && "CHALLENGE".equals(row.get("mode")) && !Store.bool(row.get("challenge_sealed"))) {
                throw conflict("请先封存独立复述");
            }
            if (!hasBody(row)) throw bad("请先填写复述");
            db.run("UPDATE recitation SET assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        }
        return detail(id);
    }

    @GetMapping("/recitations/{id}/assessments")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Object assessments(@PathVariable String id) {
        var row = db.row("SELECT revision,f3_flow FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE",id,viewer().id());
        var items = assessmentRows(id);
        return enhanced(row) ? Map.of("items",items,"revision",row.get("revision")) : Map.of("items",items);
    }

    private List<Map<String,Object>> assessmentRows(String id) {
        return db.list("""
            SELECT a.knowledge_point_id AS knowledgePointId,a.rating AS result FROM self_assessment a
            JOIN knowledge_point p ON p.id=a.knowledge_point_id WHERE a.recitation_id=? ORDER BY p.position_no
            """,id);
    }

    @PutMapping("/recitations/{id}/assessments")
    @Transactional
    public Object saveAssessments(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var row=lock(id);
        if (!"DRAFT".equals(row.get("state"))) throw revision();
        boolean enhanced = enhanced(row);
        if (enhanced) {
            requireRevision(row, input);
            if (!Store.bool(row.get("assessment_started"))) throw conflict("请先进入自评");
        } else {
            ensureNonBlankBody((String)row.get("body"));
        }
        var ratings = assessmentChoices(materials.pointRows((String)row.get("version_id")), input.get("items"));
        writeAssessments(id,ratings);
        if (enhanced) {
            db.run("UPDATE recitation SET revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
            return Map.of("items",assessmentRows(id),"revision",((Number)row.get("revision")).intValue()+1);
        }
        if (!Store.bool(row.get("assessment_started"))) {
            db.run("UPDATE recitation SET assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        } else {
            db.run("UPDATE recitation SET updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        }
        return Map.of("items",assessmentRows(id));
    }

    static Map<String,String> assessmentChoices(List<Map<String,Object>> points, Object items) {
        if (!(items instanceof List<?> entries) || entries.size()>100) throw bad("自评列表无效");
        var pointIds = new HashSet<>(points.stream().map(point -> point.get("id")).toList());
        var ratings = new LinkedHashMap<String,String>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?,?> value) || !(value.get("knowledgePointId") instanceof String point)
                    || !(value.get("result") instanceof String result) || !RESULTS.contains(result)
                    || !pointIds.contains(point) || ratings.putIfAbsent(point,result)!=null) {
                throw bad("自评知识点或结果无效");
            }
        }
        return ratings;
    }

    public static void ensureNonBlankBody(String body) {
        if (body == null || body.isBlank()) throw bad("请先填写复述");
    }

    private void writeAssessments(String id,Map<String,String> ratings) {
        db.run("DELETE FROM self_assessment WHERE recitation_id=?",id);
        ratings.forEach((point,result)->db.run("""
            INSERT INTO self_assessment(recitation_id,knowledge_point_id,version_id,rating) SELECT ?,id,version_id,? FROM knowledge_point WHERE id=?
            """,id,result,point));
    }

    @PostMapping("/recitations/{id}/complete")
    @Transactional
    public Map<String,Object> complete(@PathVariable String id,@RequestBody(required=false) Map<String,Object> input) {
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var row=lock(id);
        if ("COMPLETED".equals(row.get("state"))) return detail(id);
        if (enhanced(row)) {
            if (input == null || !input.containsKey("revision")) throw bad("请提供自评版本");
            requireRevision(row, input);
            if (input.containsKey("ratings")) throw bad("请先保存逐知识点自评");
            if (!Store.bool(row.get("assessment_started"))) throw conflict("请先进入自评");
        }
        String versionId=(String)row.get("version_id");
        var points=materials.pointRows(versionId);
        if (!hasBody(row)) throw new ApiProblem(422,"BUSINESS_RULE_VIOLATION","请先填写复述");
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
    public Object delete(@PathVariable String id,@RequestParam(required=false) String flow) {
        if (enhanced(lock(id)) && !F3_FLOW.equals(flow)) throw revision();
        db.run("UPDATE recitation SET deleted=TRUE,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        db.run("UPDATE posts SET state='DELETED' WHERE recitation_id=? AND owner_id=? AND state='ACTIVE' AND visibility='PUBLIC'",id,viewer().id());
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
                       v.title AS materialTitle,v.id AS versionId,a.rating AS latestResult,
                       a.assessed_at AS lastAssessedAt,r.id AS lastRecitationId,
                       ROW_NUMBER() OVER(PARTITION BY p.id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM self_assessment a JOIN knowledge_point p ON p.id=a.knowledge_point_id
                JOIN recitation r ON r.id=a.recitation_id AND r.version_id=p.version_id
                JOIN material_version v ON v.id=p.version_id JOIN material m ON m.id=v.material_id
                WHERE r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE AND COALESCE(m.class_id,m.context_class_id)=?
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

    private static boolean enhanced(Map<String,Object> row) {
        return F3_FLOW.equals(row.get("f3_flow"));
    }

    private static boolean hasBody(Map<String,Object> row) {
        return !Objects.toString(row.get("body"), "").isBlank()
            || !Objects.toString(row.get("supplement_body"), "").isBlank();
    }

    private void requireRevision(Map<String,Object> row, Map<String,Object> input) {
        int expected = integer(input,"revision",1,Integer.MAX_VALUE-1);
        if (expected != ((Number)row.get("revision")).intValue()) throw revision();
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
