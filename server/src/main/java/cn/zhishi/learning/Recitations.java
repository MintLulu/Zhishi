package cn.zhishi.learning;

import cn.zhishi.classes.ClassScope;
import org.springframework.http.ResponseEntity;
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
        WHERE r.user_id=? AND r.deleted=FALSE AND r.mode<>'EXAM'
        """;

    @GetMapping("/recitations")
    public Object list(@RequestParam(required=false) String classId) {
        var params=new ArrayList<Object>();
        params.add(viewer().id());
        return db.list(SUMMARY_ROWS+summaryFilter(classId,params)+" ORDER BY r.updated_at DESC,r.id DESC LIMIT 250",params.toArray());
    }

    @GetMapping("/recitations/drafts")
    public Object draftSummaries(@RequestParam(required=false) String classId,
                                 @RequestParam(required=false) String cursor) {
        var params=new ArrayList<Object>();
        params.add(viewer().id());
        String query=SUMMARY_ROWS+summaryFilter(classId,params)+" AND r.state='DRAFT'";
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

    private String summaryFilter(String classId, List<Object> params) {
        if (classId==null || classId.isBlank()) return "";
        String classroom=identifier(classId,"classId");
        scope.require(classroom);
        params.add(classroom);
        return " AND COALESCE(m.class_id,m.context_class_id)=?";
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
    @Transactional(readOnly=true, isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> detail(@PathVariable String id) {
        var row=db.row("""
            SELECT r.id,r.mode,r.keyword_snapshot AS keywords,r.body AS text,r.body,
                   CASE WHEN r.state='COMPLETED' THEN 'COMPLETE' WHEN r.assessment_started THEN 'ASSESS' ELSE 'DRAFT' END AS stage,
                   r.revision,r.updated_at AS updated,r.review_id AS reviewId,r.task_id AS taskId,
                   v.material_id AS materialId,v.id AS versionId,v.title,v.extracted_text AS content,COALESCE(m.class_id,m.context_class_id) AS classId,
                   v.version_no AS version,r.completed_at AS completedAt,
                   r.f3_flow AS flow,r.challenge_sealed AS challengeSealed,r.supplement_body AS supplementBody,r.ai_result AS aiResult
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
        String versionId=(String)row.get("versionId");
        boolean accessible=materials.accessible(versionId);
        row.put("materialAccessible",accessible);
        if (!accessible || "CHALLENGE".equals(row.get("mode"))) row.remove("keywords");
        else row.put("keywords",db.listJson(row.get("keywords")));
        boolean assessed=stage.equals("ASSESS") || stage.equals("COMPLETE");
        if (!assessed || !accessible) row.remove("content");
        if (assessed && accessible) {
            row.put("points",materials.pointRows(versionId).stream().map(p->p.get("pointText")).toList());
        }
        var items=assessed ? assessmentRows(id) : List.<Map<String,Object>>of();
        row.put("assessmentItems",items);
        row.put("ratings",items.stream().map(a->a.get("result")).toList());
        row.put("aiResult",accessible ? db.jsonObject(row.get("aiResult")) : null);
        row.replaceAll((key,value)->value instanceof Timestamp time?time.toInstant().toString():value);
        return row;
    }

    @GetMapping("/recitations/{id}/export")
    @Transactional(readOnly=true, isolation=Isolation.READ_COMMITTED)
    public ResponseEntity<Map<String,Object>> export(@PathVariable String id) {
        var record=detail(id);
        if (!"COMPLETE".equals(record.get("stage"))) throw conflict("请先完成复述");
        if (Boolean.TRUE.equals(record.get("materialAccessible"))) {
            record.put("followups",db.list("""
                SELECT prompt_key AS `key`,prompt AS question,answer FROM recitation_followups
                WHERE recitation_id=? ORDER BY prompt_key
                """,id));
        }
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=recitation-"+identifier(id,"id")+".json")
            .body(record);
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
        String versionId=(String)row.get("version_id");
        if (!materials.accessible(versionId)) throw missing();
        var words = materials.words(versionId);
        db.run("""
            UPDATE recitation SET body=?,keyword_snapshot=?,challenge_sealed=TRUE,
                revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?
            """, body, db.json(words), id);
        return detail(id);
    }

    @GetMapping("/recitations/{id}/challenge-keywords")
    public Object challengeKeywords(@PathVariable String id) {
        var row = db.row("""
            SELECT f3_flow,challenge_sealed,keyword_snapshot,version_id
            FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE
            """, id, viewer().id());
        if (!enhanced(row) || !Store.bool(row.get("challenge_sealed"))) {
            throw conflict("封存首轮后才可查看本次提示词");
        }
        if (!materials.accessible((String)row.get("version_id"))) throw missing();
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
            if (!materials.accessible((String)row.get("version_id"))) throw missing();
            if (!enhanced && input != null && input.containsKey("revision")) requireRevision(row, input);
            if (enhanced && "CHALLENGE".equals(row.get("mode")) && !Store.bool(row.get("challenge_sealed"))) {
                throw conflict("请先封存独立复述");
            }
            if (!hasBody(row)) throw bad("请先填写复述");
            db.run("UPDATE recitation SET assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        }
        return detail(id);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void savePreassessment(String id, int revision, Map<String,Object> result, List<String> questions) {
        var stored=lockAssessmentResult(id,revision);
        if (!questions.isEmpty()) {
            var followups=new ArrayList<Map<String,String>>();
            for (String question : new LinkedHashSet<>(questions)) {
                String key=uuid();
                db.run("INSERT INTO recitation_followups(recitation_id,prompt_key,prompt) VALUES(?,?,?)",id,key,question);
                followups.add(Map.of("key",key,"question",question,"answer",""));
            }
            result.put("followups",followups);
        }
        stored.put("preassessment",result);
        db.run("UPDATE recitation SET ai_result=? WHERE id=?",db.json(stored),id);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void saveAssessmentChat(String id, int revision, Map<String,Object> reply) {
        var stored=lockAssessmentResult(id,revision);
        var chats=new ArrayList<Object>();
        if (stored.get("chats") instanceof List<?> existing) chats.addAll(existing);
        chats.add(reply);
        stored.put("chats",chats);
        db.run("UPDATE recitation SET ai_result=? WHERE id=?",db.json(stored),id);
    }

    private Map<String,Object> lockAssessmentResult(String id,int revision) {
        var row=lock(id);
        requireRevision(row,Map.of("revision",revision));
        if (!enhanced(row) || !"DRAFT".equals(row.get("state")) || !Store.bool(row.get("assessment_started"))) throw revision();
        if (!materials.accessible((String)row.get("version_id"))) throw missing();
        var existing=db.jsonObject(row.get("ai_result"));
        return existing==null?new LinkedHashMap<>():existing;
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
        String versionId=(String)row.get("version_id");
        if (!materials.accessible(versionId)) throw missing();
        var ratings = assessmentChoices(materials.pointRows(versionId), input.get("items"));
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
        if ("COMPLETED".equals(row.get("state"))) {
            if (enhanced(row) && input != null && input.containsKey("items")) {
                var stored = assessmentRows(id);
                var points = stored.stream().map(item -> Map.<String,Object>of("id",item.get("knowledgePointId"))).toList();
                if (!assessmentChoices(points, input.get("items")).equals(assessmentChoices(points, stored))) {
                    throw conflict("该复述已按另一组评分完成，请重新加载查看");
                }
            }
            return detail(id);
        }
        if (enhanced(row)) {
            if (input == null || !input.containsKey("revision")) throw bad("请提供自评版本");
            requireRevision(row, input);
            if (input.containsKey("ratings")) throw bad("请先保存逐知识点自评");
            if (!Store.bool(row.get("assessment_started"))) throw conflict("请先进入自评");
        }
        String versionId=(String)row.get("version_id");
        if (!materials.accessible(versionId)) throw missing();
        var points=materials.pointRows(versionId);
        if (!hasBody(row)) throw new ApiProblem(422,"BUSINESS_RULE_VIOLATION","请先填写复述");
        if (points.isEmpty()) throw new ApiProblem(422,"NO_KNOWLEDGE_POINTS","当前版本没有知识点");
        if (enhanced(row) && input.containsKey("items")) {
            var submitted = assessmentChoices(points,input.get("items"));
            if (submitted.size() != points.size()) throw incomplete();
            writeAssessments(id,submitted);
        }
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
        var completed=db.row("""
            SELECT COALESCE(GREATEST(CURRENT_TIMESTAMP(3),TIMESTAMPADD(MICROSECOND,1000,MAX(completed_at))),
                            CURRENT_TIMESTAMP(3)) AS completed
            FROM recitation WHERE user_id=? AND version_id=? AND state='COMPLETED'
            """,viewer().id(),versionId).get("completed");
        db.run("""
            UPDATE recitation SET state='COMPLETED',completed_at=?,
              assessment_started=TRUE,revision=revision+1,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?
            """,completed,id);
        reviews.apply(id,(String)row.get("review_id"),values);
        return detail(id);
    }

    @DeleteMapping("/recitations/{id}")
    @Transactional
    public Object delete(@PathVariable String id,@RequestParam(required=false) String flow) {
        if (enhanced(lock(id)) && !F3_FLOW.equals(flow)) throw revision();
        db.run("UPDATE recitation SET deleted=TRUE,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?",id);
        db.run("UPDATE posts SET state='DELETED' WHERE recitation_id=? AND owner_id=? AND state='ACTIVE' AND NOT visibility_locked",id,viewer().id());
        cn.zhishi.social.PostImages.cleanWithdrawn(db,viewer().id());
        return ok();
    }

    @GetMapping("/recitations/{id}/insight")
    public ExpressionAnalysis.Result insight(@PathVariable String id) {
        var row=db.row("""
            SELECT body AS text,keyword_snapshot AS keywords,state,assessment_started,mode,version_id
            FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE
            """,id,viewer().id());
        if ("DRAFT".equals(row.get("state")) && !Store.bool(row.get("assessment_started")))
            throw conflict("结束复述后可以查看表达体检");
        return analysis.analyze((String)row.get("text"),
            "HINT".equals(row.get("mode")) && materials.accessible((String)row.get("version_id"))
                ? db.listJson(row.get("keywords")) : List.of());
    }

    @GetMapping("/weak-points")
    public Object weakPoints(@RequestParam(required=false) String classId,@RequestParam(defaultValue="1") int page,
                             @RequestParam(defaultValue="20") int size) {
        String classroom=classId==null || classId.isBlank() ? null : identifier(classId,"classId");
        if (classroom!=null) scope.require(classroom);
        if (page<1 || size<1 || size>100) throw bad("分页参数无效");
        var rows=db.list("""
            WITH latest AS (
                SELECT p.id AS knowledgePointId,p.point_text AS pointText,m.id AS materialId,
                       v.title AS materialTitle,v.id AS versionId,v.version_no AS version,p.position_no-1 AS pointIndex,review.id AS reviewId,CASE WHEN EXISTS (SELECT 1 FROM review_history h WHERE h.review_id=review.id AND h.action='RECALL' AND h.created_at>=r.completed_at) THEN review.rating ELSE a.rating END AS latestResult,
                       a.assessed_at AS lastAssessedAt,r.id AS lastRecitationId,
                       ROW_NUMBER() OVER(PARTITION BY p.id ORDER BY r.completed_at DESC,r.id DESC) AS rank_no
                FROM self_assessment a JOIN knowledge_point p ON p.id=a.knowledge_point_id
                JOIN recitation r ON r.id=a.recitation_id AND r.version_id=p.version_id
                JOIN material_version v ON v.id=p.version_id JOIN material m ON m.id=v.material_id
                LEFT JOIN reviews review ON review.owner_id=r.user_id AND review.knowledge_point_id=p.id
                WHERE r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE AND m.state<>'DELETED'
                  AND (m.owner_id=r.user_id AND (? IS NULL OR (m.class_id IS NULL AND m.context_class_id IS NULL))
                       OR COALESCE(m.class_id,m.context_class_id)=?)
                  AND (m.owner_id=r.user_id OR (m.state='ACTIVE' AND (m.class_id IS NOT NULL OR m.class_shared)))
            )
            SELECT knowledgePointId,pointText,materialId,materialTitle,versionId,version,pointIndex,reviewId,latestResult,lastAssessedAt,lastRecitationId
            FROM latest WHERE rank_no=1 AND latestResult IN ('MISSED','UNSURE')
            ORDER BY lastAssessedAt DESC,knowledgePointId
            """,viewer().id(),classroom,classroom);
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
