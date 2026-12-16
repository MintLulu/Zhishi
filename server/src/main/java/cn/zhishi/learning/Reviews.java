package cn.zhishi.learning;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/reviews")
public class Reviews {
    private static final String SELECT = """
        SELECT r.id,m.state AS materialState,kp.version_id AS versionId,v.material_id AS materialId,
               COALESCE(m.class_id,m.context_class_id) AS classId,
               CASE WHEN m.state<>'DELETED' AND (m.owner_id=r.owner_id OR (
                 m.state='ACTIVE' AND (m.class_id IS NOT NULL OR m.class_shared) AND EXISTS (
                   SELECT 1 FROM class_membership cm JOIN school_class c ON c.id=cm.class_id
                   WHERE cm.user_id=r.owner_id AND cm.class_id=COALESCE(m.class_id,m.context_class_id)
                     AND cm.state='ACTIVE' AND c.status='ACTIVE'
                 )
               )) THEN kp.point_text ELSE '' END AS point,kp.position_no-1 AS pointIndex,
               v.title,v.version_no AS version,r.rating,r.due,r.stage,r.state,r.note,r.priority,r.intervals
        FROM reviews r JOIN knowledge_point kp ON kp.id=r.knowledge_point_id
        JOIN material_version v ON kp.version_id=v.id JOIN material m ON m.id=v.material_id
        """;
    private final Store db;
    private final ZoneId zone;
    private final ExpressionAnalysis analysis;
    private final Materials materials;
    public Reviews(Store db, @Value("${app.timezone}") String zone, ExpressionAnalysis analysis, Materials materials) {
        this.db=db;
        this.analysis=analysis;
        this.zone=ZoneId.of(zone);
        this.materials=materials;
    }

    @GetMapping public Object list() {
        return db.list(SELECT+"""
             WHERE r.owner_id=? ORDER BY r.state='MASTERED',r.due,
             CASE r.priority WHEN 'HIGH' THEN 0 WHEN 'NORMAL' THEN 1 ELSE 2 END,r.id
             """,viewer().id())
            .stream().map(this::view).toList();
    }
    @GetMapping("/{id}/history") public Object history(@PathVariable String id) {
        check(id,false);
        return db.list("""
            SELECT r.id AS recitationId,h.action,h.rating,h.due,h.created_at AS created
            FROM review_history h LEFT JOIN recitation r
            ON r.id=h.recitation_id AND r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            WHERE h.review_id=? ORDER BY h.created_at DESC,h.id DESC LIMIT 100
            """,viewer().id(),id);
    }
    @GetMapping("/{id}/practice-draft")
    public Map<String,String> practiceDraft(@PathVariable String id) {
        check(id,false);
        return currentPractice(id).map(row -> Map.of("id",(String)row.get("id"))).orElse(Map.of());
    }
    Optional<Map<String,Object>> currentPractice(String review) {
        return db.find("""
            SELECT id,body AS text FROM recitation
            WHERE review_id=? AND user_id=? AND state='DRAFT' AND deleted=FALSE
            ORDER BY assessment_started DESC,updated_at DESC,id DESC LIMIT 1
            """,review,viewer().id());
    }
    public record GrowthEntry(String recitationId, Instant created, String rating, boolean linkedPractice) {}
    public record Trajectory(String point, int version, String note, long total, List<GrowthEntry> entries) {}

    @GetMapping("/{id}/trajectory")
    @Transactional(readOnly=true)
    public Trajectory trajectory(@PathVariable String id) {
        var task=view(check(id,false));
        int point=((Number)task.get("pointIndex")).intValue();
        var entries=db.list("""
            SELECT r.id,r.updated_at AS updated,r.review_id AS reviewId,a.rating
            FROM recitation r
            JOIN knowledge_point kp ON kp.version_id=r.version_id AND kp.position_no=?
            JOIN self_assessment a ON a.recitation_id=r.id AND a.knowledge_point_id=kp.id
            WHERE r.user_id=? AND r.version_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            ORDER BY r.updated_at DESC,r.id DESC LIMIT 50
            """,point+1,viewer().id(),task.get("versionId")).stream()
            .map(row -> new GrowthEntry((String)row.get("id"),((Timestamp)row.get("updated")).toInstant(),
                (String)row.get("rating"),id.equals(row.get("reviewId")))).toList();
        long total=db.count("""
            SELECT COUNT(*) FROM recitation WHERE user_id=? AND version_id=? AND state='COMPLETED' AND deleted=FALSE
            """,viewer().id(),task.get("versionId"));
        return new Trajectory((String)task.get("point"),((Number)task.get("version")).intValue(),
            (String)task.get("note"),total,entries);
    }

    @PutMapping("/{id}/note")
    @Transactional
    public Map<String,String> note(@PathVariable String id,@RequestBody Map<String,Object> input) {
        if(!input.containsKey("text")) throw bad("请提供卡壳笔记");
        String text=str(input,"text",400,false);
        db.row("SELECT id FROM reviews WHERE id=? AND owner_id=? FOR UPDATE",id,viewer().id());
        db.run("UPDATE reviews SET note=? WHERE id=?",text,id);
        return Map.of("note",text);
    }
    @GetMapping("/{id}/comparison")
    @Transactional(readOnly=true)
    public Object comparison(@PathVariable String id,
                             @RequestParam(defaultValue="false") boolean firstRounds,
                             @RequestParam(required=false) String recitationId) {
        if (!firstRounds) return comparison(id);
        return firstRoundComparison(id, recitationId, ClassScope.selectedClass().orElse(null));
    }

    Object comparison(String id) {
        var task=view(check(id,false));
        String snapshot="""
            SELECT r.id,r.body AS text,r.mode,r.keyword_snapshot AS keywordSnapshot,
                   h.rating,h.created_at AS created,v.version_no AS version,r.version_id AS versionId
            FROM review_history h JOIN recitation r ON r.id=h.recitation_id
            JOIN material_version v ON r.version_id=v.id
            WHERE h.review_id=? AND r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE AND h.action IN ('ASSESS','PRACTICE')
            """;
        var initial=db.find(snapshot+"""
            AND h.id=(SELECT source.id FROM review_history source
              WHERE source.review_id=h.review_id AND source.action='ASSESS'
              ORDER BY source.created_at,source.id LIMIT 1)
            """,id,viewer().id());
        var latest=db.find(snapshot+" AND h.action='PRACTICE' ORDER BY h.created_at DESC,h.id DESC LIMIT 1",id,viewer().id());
        var result=new LinkedHashMap<String,Object>();
        result.put("task",task);
        List<String> anchors=anchorTerms((String)task.get("point"));
        var first=initial.map(row -> analyzedSnapshot(row,anchors));
        var last=latest.map(row -> analyzedSnapshot(row,anchors));
        result.put("initial",first.orElse(null));
        result.put("latest",last.orElse(null));
        result.put("diff",comparisonDiff(initial.orElse(null),latest.orElse(null),anchors));
        return result;
    }
    Map<String,Object> firstRoundComparison(String id,String recitationId,String classId) {
        var task=view(check(id,false));
        if (classId!=null && task.get("classId")!=null && !classId.equals(task.get("classId"))) throw missing();

        String snapshot="""
            SELECT r.id,r.body AS text,r.mode,r.f3_flow AS flow,r.supplement_body AS supplementBody,
                   r.challenge_sealed AS challengeSealed,h.id AS historyId,h.rating,h.created_at AS created,
                   v.version_no AS version,r.version_id AS versionId
            FROM review_history h JOIN recitation r ON r.id=h.recitation_id
            JOIN material_version v ON r.version_id=v.id
            WHERE h.review_id=? AND r.user_id=? AND r.state='COMPLETED' AND r.deleted=FALSE
            """;
        String practice=snapshot+" AND h.action='PRACTICE' AND r.review_id=h.review_id";
        String recent=" ORDER BY h.created_at DESC,h.id DESC LIMIT 1";
        String owner=viewer().id();
        var current=recitationId==null ? db.find(practice+recent,id,owner).orElse(null)
            : db.row(practice+" AND r.id=?",id,owner,identifier(recitationId,"recitationId"));
        Map<String,Object> previous=null;
        if (current!=null) {
            previous=db.find(snapshot+"""
                AND (h.action='ASSESS' OR (h.action='PRACTICE' AND r.review_id=h.review_id))
                AND (h.created_at<? OR (h.created_at=? AND h.id<?))
                """+recent,id,owner,current.get("created"),current.get("created"),current.get("historyId"))
                .orElse(null);
        } else {
            current=db.find(snapshot+" AND h.action='ASSESS'"+recent,id,owner).orElse(null);
        }

        var result=new LinkedHashMap<String,Object>();
        result.put("task",task);
        result.put("previous",firstRoundSnapshot(previous));
        result.put("current",firstRoundSnapshot(current));
        result.put("challengeDiff",challengeDiff(previous,current,task.get("versionId"),anchorTerms((String)task.get("point"))));
        return result;
    }

    private static Map<String,Object> firstRoundSnapshot(Map<String,Object> record) {
        if (record==null) return null;
        var snapshot=new LinkedHashMap<>(record);
        snapshot.remove("historyId");
        snapshot.remove("challengeSealed");
        return snapshot;
    }

    Diff challengeDiff(Map<String,Object> previous,Map<String,Object> current,Object versionId,List<String> anchors) {
        if (!hasIndependentRound(previous,versionId) || !hasIndependentRound(current,versionId)
                || Objects.equals(previous.get("id"),current.get("id"))) return new Diff(false,List.of(),List.of());
        return diff(analysis.analyze((String)previous.get("text"),anchors),
                    analysis.analyze((String)current.get("text"),anchors));
    }

    private static boolean hasIndependentRound(Map<String,Object> record,Object versionId) {
        return record!=null && versionId!=null && versionId.equals(record.get("versionId"))
            && Recitations.F3_FLOW.equals(record.get("flow")) && "CHALLENGE".equals(record.get("mode"))
            && Store.bool(record.get("challengeSealed"))
            && record.get("text") instanceof String text && !text.isBlank();
    }

    private Map<String,Object> analyzedSnapshot(Map<String,Object> snapshot,List<String> anchors) {
        var words=new ArrayList<String>();
        if (!anchors.isEmpty() && "HINT".equals(snapshot.get("mode"))) words.addAll(db.listJson(snapshot.get("keywordSnapshot")));
        words.addAll(anchors);
        var result=new LinkedHashMap<>(snapshot);
        result.remove("keywordSnapshot");
        result.put("analysis",analysis.analyze(Objects.toString(snapshot.get("text"),""),uniqueTerms(words)));
        return result;
    }

    private Diff comparisonDiff(Map<String,Object> initial,Map<String,Object> latest,List<String> anchors) {
        if(initial==null || latest==null) return new Diff(false,List.of(),List.of());
        var words=new ArrayList<String>();
        if(!anchors.isEmpty() && "HINT".equals(initial.get("mode")) && "HINT".equals(latest.get("mode"))) {
            words.addAll(db.listJson(initial.get("keywordSnapshot")));
            words.addAll(db.listJson(latest.get("keywordSnapshot")));
        }
        words.addAll(anchors);
        List<String> terms=uniqueTerms(words);
        return diff(
            analysis.analyze(Objects.toString(initial.get("text"),""),terms),
            analysis.analyze(Objects.toString(latest.get("text"),""),terms));
    }

    private static List<String> anchorTerms(String point) {
        if(point==null || point.isBlank()) return List.of();
        var terms=new ArrayList<String>();
        for(String term:point.split("[，、：:；;。\\s]+")) {
            if(term.length()>=2 && term.length()<=120) terms.add(term);
        }
        return uniqueTerms(terms);
    }

    private static List<String> uniqueTerms(List<String> raw) {
        var unique=new LinkedHashMap<String,String>();
        for(String term:raw) {
            if(term==null || term.isBlank()) continue;
            unique.putIfAbsent(Normalizer.normalize(term,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT),term);
        }
        return List.copyOf(unique.values());
    }

    public record StructureEvolution(String kind,boolean initial,boolean latest,String status) {}
    public record KeywordEvolution(String word,String initial,String latest,String status) {}
    public record Diff(boolean comparable,List<StructureEvolution> structure,List<KeywordEvolution> keywords) {}

    static Diff diff(ExpressionAnalysis.Result initial,ExpressionAnalysis.Result latest) {
        if(initial==null || latest==null) return new Diff(false,List.of(),List.of());
        var structure=new ArrayList<StructureEvolution>();
        for(String kind:List.of("DEFINITION","REASON","EXAMPLE")) {
            boolean before=initial.structure().stream().anyMatch(signal -> kind.equals(signal.kind()) && signal.detected());
            boolean after=latest.structure().stream().anyMatch(signal -> kind.equals(signal.kind()) && signal.detected());
            structure.add(new StructureEvolution(kind,before,after,
                before ? (after?"KEPT":"REGRESSED") : (after?"GAINED":"MISSING")));
        }
        var before=new LinkedHashMap<String,ExpressionAnalysis.Keyword>();
        var after=new LinkedHashMap<String,ExpressionAnalysis.Keyword>();
        initial.keywords().forEach(word -> before.put(word.word().toLowerCase(Locale.ROOT),word));
        latest.keywords().forEach(word -> after.put(word.word().toLowerCase(Locale.ROOT),word));
        var words=new LinkedHashSet<>(before.keySet());
        words.addAll(after.keySet());
        var keywords=new ArrayList<KeywordEvolution>();
        for(String key:words) {
            String from=before.containsKey(key)?before.get(key).use():"NOT_FOUND";
            String to=after.containsKey(key)?after.get(key).use():"NOT_FOUND";
            String word=after.containsKey(key)?after.get(key).word():before.get(key).word();
            int change=keywordLevel(to)-keywordLevel(from);
            keywords.add(new KeywordEvolution(word,from,to,
                change>0?"IMPROVED":change<0?"REGRESSED":"NOT_FOUND".equals(to)?"MISSING":"KEPT"));
        }
        return new Diff(true,List.copyOf(structure),List.copyOf(keywords));
    }

    private static int keywordLevel(String use) {
        return switch(use) {
            case "EXPANSION_CUE" -> 2;
            case "MENTIONED" -> 1;
            default -> 0;
        };
    }

    @PutMapping("/{id}") @Transactional
    public Object update(@PathVariable String id,@RequestBody Map<String,Object> input) {
        var current=check(id,true);
        String state=choice(input,"state","PENDING","MASTERED");
        LocalDate due=date(input,"due");
        LocalDate currentDue=LocalDate.parse(current.get("due").toString());
        String currentState=(String)current.get("state");
        if(due.equals(currentDue) && state.equals(currentState)) return view(current);
        if(input.containsKey("previousDue") || input.containsKey("previousState")) {
            LocalDate previousDue=date(input,"previousDue");
            String previousState=choice(input,"previousState","PENDING","MASTERED");
            if(!previousDue.equals(currentDue) || !previousState.equals(currentState))
                throw conflict("复习计划已更新，请重新载入后再调整");
        }
        db.run("UPDATE reviews SET due=?,state=? WHERE id=?",due,state,id);
        addHistory(id,null,"ADJUST",(String)current.get("rating"),due);
        return view(check(id,false));
    }
    @PutMapping("/{id}/preferences") @Transactional
    public Object preferences(@PathVariable String id,@RequestBody Map<String,Object> input) {
        check(id,true);
        String priority=choice(input,"priority","LOW","NORMAL","HIGH");
        List<Integer> days=intervals(input.get("intervals"));
        db.run("UPDATE reviews SET priority=?,intervals=?,stage=LEAST(stage,?) WHERE id=?",
            priority,db.json(days),days.size()-1,id);
        return view(check(id,false));
    }

    @PutMapping("/batch") @Transactional
    public Object batch(@RequestBody Map<String,Object> input) {
        var ids=strings(input,"ids",50,36).stream().distinct().sorted().toList();
        var due=input.containsKey("due")?date(input,"due"):null;
        var priority=input.containsKey("priority")?choice(input,"priority","LOW","NORMAL","HIGH"):null;
        if(ids.isEmpty() || due==null && priority==null) throw bad("请选择任务和管理操作");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var result=new ArrayList<Map<String,Object>>();
        for(String rawId:ids) {
            String id=identifier(Map.of("id",rawId),"id");
            var row=check(id,true);
            if(due!=null && !due.toString().equals(row.get("due").toString())) {
                db.run("UPDATE reviews SET due=? WHERE id=?",due,id);
                addHistory(id,null,"ADJUST",(String)row.get("rating"),due);
            }
            if(priority!=null) db.run("UPDATE reviews SET priority=? WHERE id=?",priority,id);
            result.add(view(check(id,true)));
        }
        return result;
    }

    private List<Integer> intervals(Object value) {
        if(!(value instanceof List<?> items) || items.isEmpty() || items.size()>12)
            throw bad("复习周期应包含 1—12 个间隔");
        return items.stream().map(item -> {
            if(!(item instanceof Integer day) || day<1 || day>365) throw bad("每个间隔应为 1—365 天");
            return day;
        }).toList();
    }
    private List<Integer> savedIntervals(Object value) {
        return value==null ? List.of(1,3,7) : db.listJson(value).stream().map(Integer::parseInt).toList();
    }

    private LocalDate date(Map<String,Object> input, String key) {
        try {
            LocalDate date=LocalDate.parse(str(input,key,10,true));
            if(date.getYear()<2000 || date.getYear()>2100) throw bad("复习日期超出范围");
            return date;
        } catch(DateTimeParseException ex) { throw bad("复习日期格式无效"); }
    }

    private Map<String,Object> check(String id,boolean lock) {
        return db.row(SELECT+" WHERE r.id=? AND r.owner_id=?"+(lock ? " FOR UPDATE" : ""),id,viewer().id());
    }
    private Map<String,Object> view(Map<String,Object> row) {
        row.put("intervals",savedIntervals(row.get("intervals")));
        boolean available="ACTIVE".equals(row.get("materialState")) && !Objects.toString(row.get("point"),"").isBlank();
        row.put("available",available);
        row.put("dueNow",available && "PENDING".equals(row.get("state")) && !LocalDate.parse(row.get("due").toString()).isAfter(today()));
        return row;
    }
    private LocalDate today() { return LocalDate.now(zone); }

    public void apply(String recitation,String target,List<Map<String,Object>> ratings) {
        for (var value : ratings) {
            String point=(String)value.get("knowledgePointId");
            String rating=(String)value.get("result");
            String owner=viewer().id();
            var existing=db.find("""
                SELECT id,stage,intervals FROM reviews WHERE owner_id=? AND knowledge_point_id=? FOR UPDATE
                """,owner,point);
            var prior=existing.orElse(Map.of());
            String reviewId=(String)prior.get("id");
            boolean practice=reviewId!=null && reviewId.equals(target);
            var next = nextSchedule(prior,rating,practice);
            int stage = next.stage();
            LocalDate due = next.due();
            if (reviewId==null) {
                reviewId=uuid();
                db.run("INSERT INTO reviews(id,owner_id,knowledge_point_id,rating,due,stage) VALUES(?,?,?,?,?,?)",
                    reviewId,owner,point,rating,due,stage);
            } else {
                db.run("UPDATE reviews SET rating=?,state='PENDING',stage=?,due=? WHERE id=?",rating,stage,due,reviewId);
            }
            addHistory(reviewId,recitation,practice?"PRACTICE":"ASSESS",rating,due);
        }
    }
    private record Schedule(int stage, LocalDate due) {}

    private Schedule nextSchedule(Map<String,Object> prior,String rating,boolean practice) {
        var days=savedIntervals(prior.get("intervals"));
        int previous=((Number)prior.getOrDefault("stage",0)).intValue();
        int stage="MASTERED".equals(rating)?Math.max(1,previous+(practice?1:0)):0;
        stage=Math.min(stage,days.size()-1);
        int delay=switch (rating) {
            case "MASTERED" -> Math.max(3,days.get(stage));
            case "UNSURE" -> 2;
            default -> 1;
        };
        LocalDate due=today().plusDays(delay);
        return new Schedule(stage,due);
    }

    private Map<String,Object> recallTask(String id,boolean lock) {
        var row=check(id,lock);
        if (!"ACTIVE".equals(row.get("materialState")) || !materials.accessible((String)row.get("versionId")) || Objects.toString(row.get("point"),"").isBlank()) throw missing();
        return row;
    }

    @GetMapping("/{id}/recall")
    public Object reveal(@PathVariable String id) {
        var row=recallTask(id,false);
        return Map.of("point",row.get("point"),"version",row.get("version"),"title",row.get("title"));
    }

    @PostMapping("/{id}/recall") @Transactional
    public Object recall(@PathVariable String id,@RequestBody Map<String,Object> input) {
        String attempt=identifier(input,"attemptId");
        String rating=choice(input,"rating","MASTERED","MISSED","UNSURE");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var task=recallTask(id,true);
        var saved=db.find("SELECT review_id,action,rating,due FROM review_history WHERE id=? FOR UPDATE",attempt);
        if (saved.isPresent()) {
            var prior=saved.get();
            if (!id.equals(prior.get("review_id")) || !"RECALL".equals(prior.get("action")) || !rating.equals(prior.get("rating"))) {
                throw conflict("本次练习已经提交，请重新开始");
            }
            return Map.of("due",prior.get("due"),"rating",rating);
        }
        var next=nextSchedule(task,rating,true);
        db.run("UPDATE reviews SET rating=?,state='PENDING',stage=?,due=? WHERE id=?",rating,next.stage(),next.due(),id);
        db.run("INSERT INTO review_history(id,review_id,action,rating,due) VALUES(?,?,'RECALL',?,?)",attempt,id,rating,next.due());
        return Map.of("due",next.due(),"rating",rating);
    }

    private void addHistory(String review,String recitation,String action,String rating,LocalDate due) {
        db.run("INSERT INTO review_history(id,review_id,recitation_id,action,rating,due) VALUES(?,?,?,?,?,?)",
            uuid(),review,recitation,action,rating,due);
    }
}
