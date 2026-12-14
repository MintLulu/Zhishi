package cn.zhishi.study;

import static cn.zhishi.account.Security.digest;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/studies")
public class Studies {
    private static final String SELECT = """
        SELECT id,material_id AS materialId,mode,goal,state,confirmed_ms AS confirmedMs,last_ms AS lastMs,seq,summary,created_at AS created,updated_at AS updated,ended_at AS endedAt,
          timer_kind AS timerKind,course_label AS courseLabel,objective,break_minutes AS breakMinutes,
          planned_rounds AS rounds,current_round AS currentRound,break_until_ms AS breakUntilMs,task_id AS taskId
        FROM studies WHERE owner_id=?
        """;
    private final Store db;
    private final long lease;
    private final int minSeconds;
    private final int minSummary;

    public Studies(Store db,@Value("${app.study-lease-ms}") long lease,
                   @Value("${app.study-min-seconds}") int minSeconds,@Value("${app.study-min-summary}") int minSummary) {
        if (lease <= 0 || minSeconds < 0 || minSummary < 0)
            throw new IllegalArgumentException("Study settings require a positive lease and nonnegative thresholds");
        this.db=db; this.lease=lease; this.minSeconds=minSeconds; this.minSummary=minSummary;
    }

    @GetMapping public Object list() {
        return db.list(SELECT+" AND state<>'DELETED' ORDER BY updated_at DESC LIMIT 250",viewer().id())
            .stream().map(this::view).toList();
    }
    @GetMapping("/{id}") @Transactional(readOnly = true)
    public Object detail(@PathVariable String id) {
        var row=view(row(id,false));
        row.put("events",db.list("""
            SELECT seq,action,reason,created_at AS created FROM study_events WHERE study_id=? AND action<>'TICK' ORDER BY seq DESC LIMIT 100
            """,id));
        return row;
    }

    @PostMapping @Transactional
    public Object create(@RequestBody Map<String,Object> input) {
        String id=identifier(input,"id");
        String mode=choice(input,"mode","NORMAL","FOCUS");
        int goal=integer(input,"goal",1,240);
        String kind=input.containsKey("timerKind")?choice(input,"timerKind","COUNTDOWN","STOPWATCH","POMODORO"):"COUNTDOWN";
        int breaks="POMODORO".equals(kind)?integer(input,"breakMinutes",1,60):0;
        int rounds="POMODORO".equals(kind)?integer(input,"rounds",1,8):1;
        if ((long)goal*rounds>480) throw bad("单次学习计划最长 480 分钟");
        String course=str(input,"courseLabel",80,false);
        String objective=str(input,"objective",160,false);
        String material=input.get("materialId")==null?null:identifier(input,"materialId");
        String task=str(input,"taskId",36,false).isEmpty()?null:identifier(input,"taskId");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",viewer().id());
        var previous=db.find(SELECT+" AND id=?",viewer().id(),id);
        if (previous.isPresent()) {
            var existing=previous.get();
            if ("DELETED".equals(existing.get("state")) || !mode.equals(existing.get("mode"))
                || goal!=((Number)existing.get("goal")).intValue() || !kind.equals(existing.get("timerKind"))
                || breaks!=((Number)existing.get("breakMinutes")).intValue() || rounds!=((Number)existing.get("rounds")).intValue()
                || !course.equals(existing.get("courseLabel")) || !objective.equals(existing.get("objective"))
                || !Objects.equals(material,existing.get("materialId")) || !Objects.equals(task,existing.get("taskId"))) {
                throw conflict("自习请求编号已使用");
            }
            return detail(id);
        }
        if (db.find(SELECT+" AND active_owner=owner_id",viewer().id()).isPresent())
            throw conflict("已有一场自习，请先恢复或结束");
        if(material!=null) db.row("""
            SELECT id FROM material WHERE id=? AND state='ACTIVE' AND (owner_id=? OR
              ((class_id IS NOT NULL OR class_shared) AND EXISTS (
                SELECT 1 FROM class_membership cm JOIN school_class sc ON sc.id=cm.class_id
                WHERE cm.class_id=COALESCE(material.class_id,material.context_class_id)
                AND cm.user_id=? AND cm.state='ACTIVE' AND sc.status='ACTIVE'))) FOR UPDATE
            """,material,viewer().id(),viewer().id());
        if(task!=null) db.row("SELECT id FROM learning_tasks WHERE id=? AND owner_id=?",task,viewer().id());
        db.run("""
            INSERT INTO studies(id,owner_id,mode,goal,last_ms,summary,timer_kind,course_label,objective,break_minutes,planned_rounds,task_id,material_id)
            VALUES(?,?,?,?,?,'',?,?,?,?,?,?,?)
            """,id,viewer().id(),mode,goal,System.currentTimeMillis(),kind,course,objective,breaks,rounds,task,material);
        return detail(id);
    }

    @PostMapping("/{id}/events") @Transactional
    public Object event(@PathVariable String id,@RequestBody Map<String,Object> input) {
        long now=System.currentTimeMillis();
        String action=choice(input,"action","TICK","PAUSE","INTERRUPT","RESUME","END");
        int sequence=integer(input,"seq",1,Integer.MAX_VALUE-1);
        String reason=str(input,"reason",120,false);
        String submittedSummary="END".equals(action) ? str(input,"summary",4000,false) : "";
        String fingerprint=digest(db.json(List.of(action,reason,submittedSummary)));
        var row=row(id,true);
        int previous=((Number)row.get("seq")).intValue();
        if (sequence<=previous) {
            var prior=db.row("SELECT action,request_digest FROM study_events WHERE study_id=? AND seq=?",id,sequence);
            boolean transformedTick = "TICK".equals(action) && Set.of("GOAL","INTERRUPT_LEASE").contains(prior.get("action"));
            boolean matches=prior.get("request_digest") == null
                ? action.equals(prior.get("action")) || transformedTick
                : fingerprint.equals(prior.get("request_digest"));
            if (!matches) throw conflict("自习已在另一页面更新，请重新载入");
            return detail(id);
        }
        if(sequence!=previous+1) throw conflict("事件顺序无效，请重新载入");
        String state=(String)row.get("state");
        if("ENDED".equals(state)) throw conflict("自习已结束");
        long elapsed=now-((Number)row.get("lastMs")).longValue();
        boolean running="RUNNING".equals(state);
        boolean expired=expired(elapsed);
        long confirmed=((Number)row.get("confirmedMs")).longValue();
        long workMs=((Number)row.get("goal")).longValue()*60_000;
        int round=((Number)row.get("currentRound")).intValue();
        int rounds=((Number)row.get("rounds")).intValue();
        long breakUntil=((Number)row.get("breakUntilMs")).longValue();
        boolean stopwatch="STOPWATCH".equals(row.get("timerKind"));
        long goal=stopwatch ? 24*60*60_000L : workMs*round;
        long counted=running && !expired && ("PAUSE".equals(action)||"END".equals(action))
            ? Math.max(0,Math.min(elapsed,goal-confirmed)) : 0;
        String summary=(String)row.get("summary");
        Timestamp endedAt=null;

        switch(action) {
            case "TICK" -> {
                if(!running) throw conflict("请先确认继续自习");
                if(expired) {
                    state="INTERRUPTED";
                    action="INTERRUPT_LEASE";
                    reason="确认超时";
                } else {
                    counted=Math.min(elapsed,goal-confirmed);
                    if(confirmed+counted>=goal) {
                        state="PAUSED";
                        if(round<rounds) {
                            action="BREAK";
                            breakUntil=now+((Number)row.get("breakMinutes")).longValue()*60_000;
                        } else action="GOAL";
                    }
                }
            }
            case "RESUME" -> {
                if(breakUntil>now) throw conflict("休息尚未结束");
                if(breakUntil>0) {
                    if(round>=rounds) throw conflict("已完成所有轮次");
                    round++;
                    breakUntil=0;
                    goal=workMs*round;
                }
                if ((running && !expired) || confirmed>=goal) throw conflict("当前无法继续计时");
                if (running && reason.isBlank()) reason="确认超时后继续";
                state="RUNNING";
            }
            case "PAUSE" -> {
                if(!running) throw conflict("自习已暂停");
                if (expired) {
                    state="INTERRUPTED";
                    action="INTERRUPT_LEASE";
                    reason="确认超时";
                } else {
                    state="PAUSED";
                    if(confirmed+counted>=goal && round<rounds)
                        breakUntil=now+((Number)row.get("breakMinutes")).longValue()*60_000;
                }
            }
            case "INTERRUPT" -> {
                if(!running) throw conflict("自习已暂停");
                if (!expired) counted=Math.min(elapsed,Math.max(0,goal-confirmed));
                state="INTERRUPTED";
            }
            case "END" -> {
                summary=submittedSummary;
                if (running && !expired) counted=Math.min(elapsed,Math.max(0,goal-confirmed));
                state="ENDED";
                breakUntil=0;
                endedAt=Timestamp.from(Instant.ofEpochMilli(now));
            }
            default -> throw bad("事件无效");
        }
        db.run("UPDATE studies SET state=?,seq=?,last_ms=?,confirmed_ms=?,summary=?,ended_at=?,current_round=?,break_until_ms=? WHERE id=?",
            state,sequence,now,confirmed+counted,summary,endedAt,round,breakUntil,id);
        db.run("INSERT INTO study_events(study_id,seq,action,millis,reason,request_digest) VALUES(?,?,?,?,?,?)",
            id,sequence,action,counted,reason,fingerprint);
        return detail(id);
    }

    @PutMapping("/{id}/summary") @Transactional
    public Object summary(@PathVariable String id,@RequestBody Map<String,Object> input) {
        if (!"ENDED".equals(row(id,true).get("state"))) throw conflict("请先结束自习");
        String summary=str(input,"summary",4000,false);
        db.run("UPDATE studies SET summary=? WHERE id=?",summary,id);
        if(eligibility(row(id,false))!=null) retract(id);
        return detail(id);
    }
    @DeleteMapping("/{id}") @Transactional
    public Object delete(@PathVariable String id) {
        var state=db.row("SELECT state FROM studies WHERE id=? AND owner_id=? FOR UPDATE",id,viewer().id()).get("state");
        if ("DELETED".equals(state)) return ok();
        db.run("UPDATE studies SET state='DELETED' WHERE id=?",id);
        retract(id);
        return ok();
    }
    private void retract(String id) {
        db.run("DELETE FROM post_reactions WHERE post_id IN (SELECT id FROM posts WHERE study_id=? AND owner_id=?)",id,viewer().id());
        db.run("""
            UPDATE posts SET state='DELETED'
            WHERE study_id=? AND owner_id=? AND state='ACTIVE' AND NOT visibility_locked
            """,id,viewer().id());
        cn.zhishi.social.PostImages.cleanWithdrawn(db,viewer().id());
    }

    private Map<String,Object> row(String id,boolean lock) {
        return db.row(SELECT+" AND id=? AND state<>'DELETED'"+(lock?" FOR UPDATE":""),viewer().id(),id);
    }
    public String shareReason(String id,boolean lock) { return eligibility(row(id,lock)); }
    private String eligibility(Map<String,Object> row) {
        long elapsed=((Number)row.get("confirmedMs")).longValue();
        String summary=(String)row.get("summary");
        if (!"ENDED".equals(row.get("state"))) return "请先结束自习";
        // An immediate END can settle a short tail, but cannot by itself qualify a share.
        if (elapsed<=0 || ((Number)row.get("seq")).intValue()<2) return "至少需要一段已确认的学习时间";
        if (elapsed<minSeconds*1000L) return "有效学习时长至少需要 " + minSeconds + " 秒";
        if (summary.isBlank()) return "请填写自习总结";
        if (summary.codePointCount(0,summary.length())<minSummary) return "自习总结至少需要 " + minSummary + " 个字符";
        return null;
    }
    private boolean expired(long elapsed) {
        return elapsed<0 || elapsed>lease;
    }
    private Map<String,Object> view(Map<String,Object> row) {
        long last=((Number)row.remove("lastMs")).longValue();
        if ("RUNNING".equals(row.get("state")) && expired(System.currentTimeMillis()-last))
            row.put("state","INTERRUPTED");
        String reason=eligibility(row);
        row.put("eligible",reason==null);
        row.put("eligibilityReason",reason);
        row.put("studyLeaseMs",lease);
        long breakUntil=((Number)row.remove("breakUntilMs")).longValue();
        row.put("onBreak",breakUntil>0);
        row.put("breakMs",Math.max(0,breakUntil-System.currentTimeMillis()));
        return row;
    }
}
