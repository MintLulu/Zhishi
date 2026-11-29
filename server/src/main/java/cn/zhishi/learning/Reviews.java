package cn.zhishi.learning;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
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
        SELECT r.id,r.version_id AS versionId,v.material_id AS materialId,v.points,r.point_idx AS pointIndex,
        v.title,v.version,r.rating,r.due,r.stage,r.state,r.note,r.priority,r.intervals
        FROM reviews r JOIN material_versions v ON r.version_id=v.id
        """;
    private final Store db;
    private final ZoneId zone;
    public Reviews(Store db, @Value("${app.timezone}") String zone) { this.db=db; this.zone=ZoneId.of(zone); }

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
            SELECT r.id AS recitationId,h.action,h.rating,h.due,h.created
            FROM review_history h LEFT JOIN recitations r
            ON r.id=h.recitation_id AND r.owner_id=? AND r.state='COMPLETE'
            WHERE h.review_id=? ORDER BY h.created DESC,h.id DESC LIMIT 100
            """,viewer().id(),id);
    }
    @GetMapping("/{id}/practice-draft")
    public Map<String,String> practiceDraft(@PathVariable String id) {
        check(id,false);
        return currentPractice(id).map(row -> Map.of("id",(String)row.get("id"))).orElse(Map.of());
    }
    Optional<Map<String,Object>> currentPractice(String review) {
        return db.find("""
            SELECT id,text FROM recitations
            WHERE review_id=? AND owner_id=? AND state IN ('DRAFT','ASSESS')
            ORDER BY state='ASSESS' DESC,updated DESC,id DESC LIMIT 1
            """,review,viewer().id());
    }
    public record GrowthEntry(String recitationId, Instant created, String rating, boolean linkedPractice) {}
    public record Trajectory(String point, int version, String note, long total, List<GrowthEntry> entries) {}

    @GetMapping("/{id}/trajectory")
    @Transactional(readOnly=true)
    public Trajectory trajectory(@PathVariable String id) {
        var task=view(check(id,false));
        int point=((Number)task.get("pointIndex")).intValue();
        String filter=" FROM recitations WHERE owner_id=? AND version_id=? AND state='COMPLETE'";
        Object[] scope={viewer().id(),task.get("versionId")};
        var entries=db.list("""
            SELECT id,updated,review_id AS reviewId,ratings
            """+filter+" ORDER BY updated DESC,id DESC LIMIT 50",scope).stream()
            .map(row -> new GrowthEntry((String)row.get("id"),((Timestamp)row.get("updated")).toInstant(),
                db.listJson(row.get("ratings")).get(point),id.equals(row.get("reviewId")))).toList();
        return new Trajectory((String)task.get("point"),((Number)task.get("version")).intValue(),
            (String)task.get("note"),db.count("SELECT COUNT(*)"+filter,scope),entries);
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
    public Object comparison(@PathVariable String id) {
        var task=view(check(id,false));
        String snapshot="""
            SELECT r.id,r.text,h.rating,h.created,v.version
            FROM review_history h JOIN recitations r ON r.id=h.recitation_id
            JOIN material_versions v ON r.version_id=v.id
            WHERE h.review_id=? AND r.owner_id=? AND r.state='COMPLETE' AND h.action IN ('ASSESS','PRACTICE')
            """;
        var initial=db.find(snapshot+"""
            AND h.id=(SELECT source.id FROM review_history source
              WHERE source.review_id=h.review_id AND source.action='ASSESS'
              ORDER BY source.created,source.id LIMIT 1)
            """,id,viewer().id());
        var latest=db.find(snapshot+" AND h.action='PRACTICE' ORDER BY h.created DESC,h.id DESC LIMIT 1",id,viewer().id());
        var result=new LinkedHashMap<String,Object>();
        result.put("task",task);
        result.put("initial",initial.orElse(null));
        result.put("latest",latest.orElse(null));
        return result;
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
        var points=db.listJson(row.remove("points"));
        row.put("intervals",savedIntervals(row.get("intervals")));
        row.put("point",points.get(((Number)row.get("pointIndex")).intValue()));
        row.put("dueNow","PENDING".equals(row.get("state")) && !LocalDate.parse(row.get("due").toString()).isAfter(today()));
        return row;
    }
    private LocalDate today() { return LocalDate.now(zone); }

    public void apply(String recitation,String version,String target,List<String> ratings,boolean keep) {
        if (target!=null) check(target,true);
        for(int index=0;index<ratings.size();index++) {
            String rating=ratings.get(index);
            var existing=db.find("""
                SELECT id,stage,due,state,intervals FROM reviews WHERE owner_id=? AND version_id=? AND point_idx=? FOR UPDATE
                """,viewer().id(),version,index);
            String reviewId=existing.map(row -> (String)row.get("id")).orElse(null);
            if(reviewId!=null && reviewId.equals(target)) {
                var row=existing.orElseThrow();
                var days=savedIntervals(row.get("intervals"));
                int stage=Math.min(((Number)row.get("stage")).intValue(),days.size()-1);
                boolean mastered="MASTERED".equals(rating);
                int next=mastered ? Math.min(stage+1,days.size()-1) : stage;
                LocalDate due=today().plusDays(days.get(next));
                db.run("UPDATE reviews SET rating=?,state=?,stage=?,due=? WHERE id=?",rating,mastered && !keep ? "MASTERED" : "PENDING",next,due,reviewId);
                addHistory(reviewId,recitation,"PRACTICE",rating,due);
            } else if (!"MASTERED".equals(rating)) {
                LocalDate due=today().plusDays(1);
                if(reviewId==null) {
                    reviewId=uuid();
                    db.run("INSERT INTO reviews(id,owner_id,version_id,point_idx,rating,due) VALUES(?,?,?,?,?,?)",
                        reviewId,viewer().id(),version,index,rating,due);
                } else {
                    var row=existing.orElseThrow();
                    if ("PENDING".equals(row.get("state"))) {
                        due=LocalDate.parse(row.get("due").toString());
                        db.run("UPDATE reviews SET rating=?,due=? WHERE id=?",rating,due,reviewId);
                    } else {
                        due=today().plusDays(savedIntervals(row.get("intervals")).get(0));
                        db.run("UPDATE reviews SET rating=?,state='PENDING',stage=0,due=? WHERE id=?",rating,due,reviewId);
                    }
                }
                addHistory(reviewId,recitation,"ASSESS",rating,due);
            }
        }
    }
    private void addHistory(String review,String recitation,String action,String rating,LocalDate due) {
        db.run("INSERT INTO review_history(id,review_id,recitation_id,action,rating,due) VALUES(?,?,?,?,?,?)",
            uuid(),review,recitation,action,rating,due);
    }
}
