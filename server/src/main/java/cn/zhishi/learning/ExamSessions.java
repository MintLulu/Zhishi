package cn.zhishi.learning;

import cn.zhishi.ai.AiRequestLimit;
import cn.zhishi.ai.DifyWorkflow;
import cn.zhishi.ai.DifyWorkflow.Operation;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;

/**
 * F3 迭代三：课程级备考对话与 AI 掌握评估。
 * 状态：IN_PROGRESS → ENDED → EVALUATING（AI 建议已出，待学生核对）/ FAILED（可重试或手动）→ COMPLETED。
 * AI 调用都在事务之外完成，写入前按 revision 复核，避免长时间持有行锁。
 */
@RestController
@RequestMapping("/api/v1/exam-sessions")
public class ExamSessions {
    private static final String SESSION = """
        SELECT id,course_id AS courseId,course_title AS courseTitle,state,point_count AS pointCount,truncated,
               current_seq AS currentSeq,revision,ai_source AS aiSource,failure,created_at AS created,
               updated_at AS updated,ended_at AS endedAt,completed_at AS completedAt
        FROM exam_session""";
    private static final String POINTS = """
        SELECT seq,knowledge_point_id AS knowledgePointId,version_id AS versionId,material_title AS materialTitle,
               point_text AS pointText,sources,state,ai_result AS aiResult,ai_reason AS aiReason,
               ai_confidence AS aiConfidence,ai_evidence AS aiEvidence,final_result AS finalResult
        FROM exam_session_point WHERE session_id=? ORDER BY seq""";
    private static final Set<String> REVIEWABLE = Set.of("EVALUATING", "FAILED");

    private final Store db;
    private final Materials materials;
    private final Reviews reviews;
    private final DifyWorkflow workflow;
    private final AiRequestLimit limits;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public ExamSessions(Store db, Materials materials, Reviews reviews, DifyWorkflow workflow, AiRequestLimit limits,
                        TransactionTemplate tx, ObjectMapper json) {
        this.db = db; this.materials = materials; this.reviews = reviews; this.workflow = workflow;
        this.limits = limits; this.tx = tx; this.json = json;
    }

    // ---------------------------------------------------------------- scope

    @GetMapping("/scope")
    public Map<String, Object> scope(@RequestParam String courseId) {
        var course = course(identifier(courseId, "courseId"));
        var scope = collect(courseId);
        var response = new LinkedHashMap<String, Object>();
        response.put("course", course);
        response.put("materials", scope.materials());
        response.put("unavailable", scope.unavailable());
        response.put("pointCount", Math.min(scope.items().size(), ExamTutor.MAX_POINTS));
        response.put("totalPoints", scope.items().size());
        response.put("truncated", scope.items().size() > ExamTutor.MAX_POINTS);
        response.put("ready", !scope.items().isEmpty());
        return response;
    }

    private record Scope(List<Map<String, Object>> materials, int unavailable, List<ExamTutor.Item> items) {}

    private Map<String, Object> course(String courseId) {
        return db.row("SELECT id,title FROM library_courses WHERE id=? AND owner_id=?", courseId, viewer().id());
    }

    private Scope collect(String courseId) {
        String owner = viewer().id();
        var linked = db.list("""
            SELECT ch.title AS chapterTitle,lm.material_id AS materialId,v.id AS versionId,v.title,v.version_no AS version,
                   (SELECT COUNT(*) FROM knowledge_point p WHERE p.version_id=v.id) AS pointCount
            FROM library_chapters ch
            JOIN library_materials lm ON lm.chapter_id=ch.id
            LEFT JOIN material m ON m.id=lm.material_id AND m.state='ACTIVE'
              AND (m.owner_id=? OR ((m.visibility='CLASS' OR m.class_shared) AND EXISTS (
                SELECT 1 FROM class_membership cm JOIN school_class sc ON sc.id=cm.class_id
                WHERE cm.user_id=? AND cm.class_id=COALESCE(m.class_id,m.context_class_id)
                  AND cm.state='ACTIVE' AND sc.status='ACTIVE'
              )))
            LEFT JOIN material_version v ON v.id=m.current_version_id AND v.material_id=m.id
            WHERE ch.course_id=? AND ch.archived=FALSE
            ORDER BY ch.created_at,ch.id,lm.created_at,lm.material_id
            """, owner, owner, courseId);
        var usable = new ArrayList<Map<String, Object>>();
        int unavailable = 0;
        for (var row : linked) {
            String versionId = (String) row.get("versionId");
            if (versionId == null || !materials.accessible(versionId)) { unavailable++; continue; }
            row.put("pointCount", ((Number) row.get("pointCount")).intValue());
            usable.add(row);
        }
        var rows = new ArrayList<Map<String, Object>>();
        for (var material : usable) {
            for (var point : materials.pointRows((String) material.get("versionId"))) {
                var row = new HashMap<String, Object>();
                row.put("knowledgePointId", point.get("id"));
                row.put("pointText", point.get("pointText"));
                row.put("versionId", material.get("versionId"));
                row.put("materialId", material.get("materialId"));
                row.put("materialTitle", material.get("title"));
                row.put("chapterTitle", material.get("chapterTitle"));
                rows.add(row);
            }
        }
        return new Scope(usable, unavailable, ExamTutor.dedupe(rows));
    }

    // ---------------------------------------------------------------- create / read

    @GetMapping
    public Object list(@RequestParam(required = false) String courseId) {
        String filter = courseId == null ? "" : " AND s.course_id=?";
        var args = new ArrayList<Object>(List.of(viewer().id()));
        if (courseId != null) args.add(identifier(courseId, "courseId"));
        return Map.of("items", db.list("""
            SELECT s.id,s.course_id AS courseId,s.course_title AS courseTitle,s.state,s.point_count AS pointCount,
                   s.created_at AS created,s.updated_at AS updated,
                   (SELECT COUNT(*) FROM exam_session_point p WHERE p.session_id=s.id AND p.state IN ('ANSWERED','SKIPPED')) AS done
            FROM exam_session s WHERE s.user_id=? AND s.deleted=FALSE""" + filter
            + " ORDER BY s.updated_at DESC,s.id LIMIT 50", args.toArray()));
    }

    @PostMapping
    public Map<String, Object> create(@RequestBody Map<String, Object> input) {
        String courseId = identifier(input, "courseId");
        String requestId = identifier(input, "requestId");
        String owner = viewer().id();
        var existing = db.find("SELECT id FROM exam_session WHERE user_id=? AND request_id=?", owner, requestId);
        if (existing.isPresent()) return detail((String) existing.get().get("id"));
        var course = course(courseId);
        var scope = collect(courseId);
        if (scope.items().isEmpty()) {
            throw new ApiProblem(422, "NO_KNOWLEDGE_POINTS", "该课程下没有可用的知识点，请先在知识库添加材料并确认知识点");
        }
        var items = scope.items().subList(0, Math.min(scope.items().size(), ExamTutor.MAX_POINTS));
        String id = uuid();
        var access = access(owner, id, input);
        var question = generate(access, String.valueOf(course.get("title")), "ASK", 1, items.size(), items.get(0),
            List.of(), null, () -> ExamTutor.fallbackQuestion(items.get(0), 1, items.size()));
        try {
            tx.executeWithoutResult(status -> {
                db.run("""
                    INSERT INTO exam_session(id,user_id,request_id,course_id,course_title,point_count,truncated,current_seq,ai_source)
                    VALUES(?,?,?,?,?,?,?,1,?)
                    """, id, owner, requestId, courseId, course.get("title"), items.size(),
                    scope.items().size() > items.size(), question.source() == null ? null : db.json(question.source()));
                for (int i = 0; i < items.size(); i++) {
                    var item = items.get(i);
                    db.run("""
                        INSERT INTO exam_session_point(session_id,seq,knowledge_point_id,version_id,material_title,point_text,sources,state)
                        VALUES(?,?,?,?,?,?,?,?)
                        """, id, i + 1, item.knowledgePointId(), item.versionId(), item.materialTitle(), item.pointText(),
                        db.json(item.sources()), i == 0 ? "ASKED" : "PENDING");
                }
                message(id, "TUTOR", "QUESTION", 1, question.text(), question.ai(), null);
            });
        } catch (DuplicateKeyException repeated) {
            return detail((String) db.row("SELECT id FROM exam_session WHERE user_id=? AND request_id=?", owner, requestId).get("id"));
        }
        return detail(id);
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable String id) {
        var session = session(id, false);
        boolean running = "IN_PROGRESS".equals(session.get("state"));
        var points = new ArrayList<Map<String, Object>>();
        int done = 0;
        for (var row : db.list(POINTS, id)) {
            String state = (String) row.get("state");
            boolean finished = "ANSWERED".equals(state) || "SKIPPED".equals(state);
            if (finished) done++;
            var point = new LinkedHashMap<String, Object>();
            point.put("seq", row.get("seq"));
            point.put("state", state);
            point.put("materialTitle", row.get("materialTitle"));
            // 进行中只展示已答完的点，当前题和未问的题不泄露原文。
            if (!running || finished) {
                point.put("pointText", row.get("pointText"));
                point.put("sources", sources(row.get("sources")).stream()
                    .map(s -> Map.of("materialTitle", String.valueOf(s.get("materialTitle")),
                        "chapterTitle", String.valueOf(s.get("chapterTitle")))).toList());
            }
            point.put("aiResult", row.get("aiResult"));
            point.put("aiReason", row.get("aiReason"));
            point.put("aiConfidence", row.get("aiConfidence"));
            point.put("aiEvidence", row.get("aiEvidence") == null ? List.of() : read(row.get("aiEvidence"), new TypeReference<List<Integer>>() {}));
            point.put("finalResult", row.get("finalResult"));
            points.add(point);
        }
        session.put("aiSource", session.get("aiSource") == null ? null : db.jsonObject(session.get("aiSource")));
        session.put("truncated", Store.bool(session.get("truncated")));
        session.put("done", done);
        session.put("points", points);
        return session;
    }

    @GetMapping("/{id}/messages")
    public Map<String, Object> messages(@PathVariable String id, @RequestParam(defaultValue = "0") int after,
                                        @RequestParam(defaultValue = "50") int limit) {
        session(id, false);
        int size = Math.max(1, Math.min(limit, 100));
        var rows = db.list("""
            SELECT seq,role,kind,point_seq AS pointSeq,content,ai_generated AS ai,created_at AS created
            FROM exam_message WHERE session_id=? AND seq>? ORDER BY seq LIMIT ?
            """, id, Math.max(0, after), size + 1);
        boolean more = rows.size() > size;
        var items = rows.subList(0, Math.min(rows.size(), size)).stream().map(row -> db.booleans(row, "ai")).toList();
        return Map.of("items", items, "hasMore", more);
    }

    @GetMapping("/{id}/ai-source")
    public Object aiSource(@PathVariable String id) {
        session(id, false);
        return workflow.assessmentSources(viewer().id(), id, true);
    }

    // ---------------------------------------------------------------- dialogue

    @PostMapping("/{id}/turns")
    public Map<String, Object> turn(@PathVariable String id, @RequestBody Map<String, Object> input) {
        String requestId = identifier(input, "requestId");
        String action = choice(input, "action", "ANSWER", "CLARIFY", "HINT", "SKIP");
        String content = str(input, "content", 4000, "ANSWER".equals(action) || "CLARIFY".equals(action));
        var replay = replay(id, requestId);
        if (replay != null) return replay;
        var session = session(id, false);
        if (!"IN_PROGRESS".equals(session.get("state"))) throw conflict("本次备考已结束，不能继续作答");
        int revision = ((Number) session.get("revision")).intValue();
        int current = ((Number) session.get("currentSeq")).intValue();
        // 页面带上自己看到的题号：旧页面的回答不能落到别的知识点上。
        if (input.get("seq") != null && integer(input, "seq", 1, Integer.MAX_VALUE - 1) != current) {
            throw conflict("会话已在别处更新，请刷新后继续");
        }
        int total = ((Number) session.get("pointCount")).intValue();
        var points = db.list(POINTS, id);
        var currentPoint = item(points.get(current - 1));
        String courseTitle = (String) session.get("courseTitle");
        var access = access(viewer().id(), id, input);

        boolean advance = "ANSWER".equals(action) || "SKIP".equals(action);
        int next = current + 1;
        Generated reply = null;
        if (advance && next <= total) {
            var nextPoint = item(points.get(next - 1));
            reply = generate(access, courseTitle, "ASK", next, total, nextPoint, List.of(), null,
                () -> ExamTutor.fallbackQuestion(nextPoint, next, total));
        } else if ("HINT".equals(action)) {
            int hints = hintsUsed(id, current);
            reply = generate(access, courseTitle, "HINT", current, total, currentPoint, dialogue(id, current), content,
                () -> ExamTutor.fallbackHint(currentPoint, hints));
        } else if ("CLARIFY".equals(action)) {
            reply = generate(access, courseTitle, "CLARIFY", current, total, currentPoint, dialogue(id, current), content,
                ExamTutor::fallbackClarify);
        }
        final Generated tutor = reply;
        try {
            tx.executeWithoutResult(status -> {
                var locked = session(id, true);
                if (((Number) locked.get("revision")).intValue() != revision || !"IN_PROGRESS".equals(locked.get("state"))) {
                    throw conflict("会话已在别处更新，请刷新后继续");
                }
                String studentText = switch (action) {
                    case "SKIP" -> content.isEmpty() ? "跳过这一题" : content;
                    case "HINT" -> content.isEmpty() ? "请给我一点提示" : content;
                    default -> content;
                };
                message(id, "STUDENT", action.equals("ANSWER") ? "ANSWER" : action, current, studentText, false, requestId);
                if (advance) {
                    db.run("UPDATE exam_session_point SET state=? WHERE session_id=? AND seq=?",
                        "ANSWER".equals(action) ? "ANSWERED" : "SKIPPED", id, current);
                }
                if (advance && next <= total) {
                    db.run("UPDATE exam_session_point SET state='ASKED' WHERE session_id=? AND seq=?", id, next);
                    message(id, "TUTOR", "QUESTION", next, tutor.text(), tutor.ai(), null);
                    db.run("UPDATE exam_session SET current_seq=?,revision=revision+1 WHERE id=?", next, id);
                } else if (advance) {
                    message(id, "SYSTEM", "END", null, "所有知识点都问完了，可以开始评估。", false, null);
                    db.run("""
                        UPDATE exam_session SET state='ENDED',current_seq=NULL,ended_at=CURRENT_TIMESTAMP(3),revision=revision+1 WHERE id=?
                        """, id);
                } else {
                    message(id, "TUTOR", "HINT".equals(action) ? "HINT" : "REPLY", current, tutor.text(), tutor.ai(), null);
                    db.run("UPDATE exam_session SET revision=revision+1 WHERE id=?", id);
                }
                if (tutor != null && tutor.source() != null) {
                    db.run("UPDATE exam_session SET ai_source=? WHERE id=?", db.json(tutor.source()), id);
                }
            });
        } catch (DuplicateKeyException repeated) {
            var again = replay(id, requestId);
            if (again != null) return again;
            throw conflict("会话已在别处更新，请刷新后继续");
        }
        return replay(id, requestId);
    }

    /** 同一 requestId 重发时返回第一次的结果，不重复写消息。 */
    private Map<String, Object> replay(String id, String requestId) {
        session(id, false);
        var first = db.find("SELECT seq FROM exam_message WHERE session_id=? AND request_id=?", id, requestId);
        if (first.isEmpty()) return null;
        int seq = ((Number) first.get().get("seq")).intValue();
        var following = db.find("SELECT MIN(seq) AS seq FROM exam_message WHERE session_id=? AND seq>? AND role='STUDENT'", id, seq)
            .map(row -> row.get("seq")).orElse(null);
        int end = following == null ? Integer.MAX_VALUE : ((Number) following).intValue() - 1;
        var items = db.list("""
            SELECT seq,role,kind,point_seq AS pointSeq,content,ai_generated AS ai,created_at AS created
            FROM exam_message WHERE session_id=? AND seq>=? AND seq<=? ORDER BY seq
            """, id, seq, end).stream().map(row -> db.booleans(row, "ai")).toList();
        return Map.of("messages", items, "session", detail(id));
    }

    @PostMapping("/{id}/end")
    public Map<String, Object> end(@PathVariable String id) {
        tx.executeWithoutResult(status -> {
            var session = session(id, true);
            if (!"IN_PROGRESS".equals(session.get("state"))) return;
            message(id, "SYSTEM", "END", null, "已提前结束，未作答的知识点不参与评估。", false, null);
            db.run("""
                UPDATE exam_session SET state='ENDED',current_seq=NULL,ended_at=CURRENT_TIMESTAMP(3),revision=revision+1 WHERE id=?
                """, id);
        });
        return detail(id);
    }

    // ---------------------------------------------------------------- assessment

    @PostMapping("/{id}/evaluate")
    public Map<String, Object> evaluate(@PathVariable String id, @RequestBody(required = false) Map<String, Object> input) {
        var session = session(id, false);
        String state = (String) session.get("state");
        if ("EVALUATING".equals(state) || "COMPLETED".equals(state)) return withNotice(detail(id), null);
        if (!"ENDED".equals(state) && !"FAILED".equals(state)) throw conflict("请先结束本次备考再评估");
        int revision = ((Number) session.get("revision")).intValue();
        var points = db.list(POINTS, id);
        var evaluable = points.stream().filter(p -> Set.of("ANSWERED", "SKIPPED").contains(p.get("state"))).toList();
        if (evaluable.isEmpty()) throw new ApiProblem(422, "NOTHING_TO_ASSESS", "本次没有作答的知识点，无需评估");

        var suggestions = new LinkedHashMap<Integer, ExamTutor.Suggestion>();
        var pending = new ArrayList<Map<String, Object>>();
        for (var point : evaluable) {
            int seq = ((Number) point.get("seq")).intValue();
            if ("SKIPPED".equals(point.get("state"))) {
                var turns = dialogue(id, seq).stream().map(m -> ((Number) m.get("seq")).intValue()).toList();
                suggestions.put(seq, new ExamTutor.Suggestion("MISSED", "本题选择了跳过，没有作答。", "HIGH", turns));
            } else if (point.get("aiResult") != null) {
                suggestions.put(seq, new ExamTutor.Suggestion((String) point.get("aiResult"), (String) point.get("aiReason"),
                    (String) point.get("aiConfidence"), read(point.get("aiEvidence"), new TypeReference<List<Integer>>() {})));
            } else {
                pending.add(point);
            }
        }
        var access = access(viewer().id(), id, input == null ? Map.of() : input);
        String notice = null;
        boolean failed = false;
        Map<String, String> used = null;
        if (!pending.isEmpty() && !access.available()) {
            notice = "AI 评估尚未配置，请逐点手动评定";
        } else if (!pending.isEmpty()) {
            used = workflow.usedSource(access);
            for (int from = 0; from < pending.size(); from += ExamTutor.EVAL_BATCH) {
                var batch = pending.subList(from, Math.min(pending.size(), from + ExamTutor.EVAL_BATCH));
                var turnsByPoint = new HashMap<Integer, Set<Integer>>();
                var items = new ArrayList<Map<String, Object>>();
                for (var point : batch) {
                    int seq = ((Number) point.get("seq")).intValue();
                    var turns = dialogue(id, seq);
                    turnsByPoint.put(seq, new HashSet<>(turns.stream().map(m -> ((Number) m.get("seq")).intValue()).toList()));
                    var item = new LinkedHashMap<String, Object>();
                    item.put("seq", seq);
                    item.put("pointText", point.get("pointText"));
                    item.put("reference", reference((String) point.get("versionId"), (String) point.get("pointText"), ExamTutor.EVAL_REFERENCE));
                    item.put("turns", turns);
                    items.add(item);
                }
                Optional<JsonNode> value;
                try {
                    value = limits.run(access.owner(), () -> workflow.run(access, Operation.EXAM_EVAL,
                        ExamTutor.evalRequest((String) session.get("courseTitle"), items)));
                } catch (RuntimeException unavailable) {
                    value = Optional.empty();
                }
                var parsed = ExamTutor.suggestions(value.orElse(null), turnsByPoint);
                suggestions.putAll(parsed);
                if (parsed.size() < batch.size()) failed = true;
            }
            if (failed) notice = "部分知识点 AI 评估未成功，可重试，或直接手动评定";
        }
        final boolean failedFinal = failed;
        final String failure = notice;
        final Map<String, String> source = used;
        tx.executeWithoutResult(status -> {
            var locked = session(id, true);
            if (((Number) locked.get("revision")).intValue() != revision) throw conflict("会话已在别处更新，请刷新后重试");
            suggestions.forEach((seq, s) -> db.run("""
                UPDATE exam_session_point SET ai_result=?,ai_reason=?,ai_confidence=?,ai_evidence=? WHERE session_id=? AND seq=?
                """, s.result(), s.reason(), s.confidence(), db.json(s.evidence()), id, seq));
            db.run("UPDATE exam_session SET state=?,failure=?,revision=revision+1" + (source == null ? "" : ",ai_source=?")
                    + " WHERE id=?", source == null
                    ? new Object[] {failedFinal ? "FAILED" : "EVALUATING", failure, id}
                    : new Object[] {failedFinal ? "FAILED" : "EVALUATING", failure, db.json(source), id});
        });
        return withNotice(detail(id), notice);
    }

    @PutMapping("/{id}/assessment")
    public Map<String, Object> saveAssessment(@PathVariable String id, @RequestBody Map<String, Object> input) {
        tx.executeWithoutResult(status -> {
            var session = session(id, true);
            if (!REVIEWABLE.contains(session.get("state"))) throw conflict("当前状态不能修改评估");
            requireRevision(session, input);
            var choices = choices(id, input, false);
            choices.forEach((seq, result) ->
                db.run("UPDATE exam_session_point SET final_result=? WHERE session_id=? AND seq=?", result, id, seq));
            db.run("UPDATE exam_session SET revision=revision+1 WHERE id=?", id);
        });
        return detail(id);
    }

    @PostMapping("/{id}/confirm")
    public Map<String, Object> confirm(@PathVariable String id, @RequestBody Map<String, Object> input) {
        tx.executeWithoutResult(status -> {
            db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", viewer().id());
            var session = session(id, true);
            if ("COMPLETED".equals(session.get("state"))) {
                var stored = new LinkedHashMap<Integer, String>();
                db.list(POINTS, id).stream().filter(p -> p.get("finalResult") != null)
                    .forEach(p -> stored.put(((Number) p.get("seq")).intValue(), (String) p.get("finalResult")));
                if (input.containsKey("items") && !choices(id, input, true).equals(stored)) {
                    throw conflict("本次备考已按另一组结果确认，请刷新查看");
                }
                return;
            }
            if (!REVIEWABLE.contains(session.get("state"))) throw conflict("请先完成评估再确认");
            requireRevision(session, input);
            var choices = choices(id, input, true);
            choices.forEach((seq, result) ->
                db.run("UPDATE exam_session_point SET final_result=? WHERE session_id=? AND seq=?", result, id, seq));
            schedule(id, choices);
            db.run("""
                UPDATE exam_session SET state='COMPLETED',failure=NULL,completed_at=CURRENT_TIMESTAMP(3),revision=revision+1 WHERE id=?
                """, id);
        });
        return detail(id);
    }

    /** 按材料版本各写一条 EXAM 复述记录 + 逐点自评，再交给 Reviews 统一排期；薄弱点、报告自动复用。 */
    private void schedule(String id, Map<Integer, String> choices) {
        String owner = viewer().id();
        var byVersion = new LinkedHashMap<String, List<Map<String, Object>>>();
        var answers = new HashMap<String, StringBuilder>();
        for (var point : db.list(POINTS, id)) {
            int seq = ((Number) point.get("seq")).intValue();
            String result = choices.get(seq);
            if (result == null) continue;
            String said = dialogue(id, seq).stream().filter(m -> "STUDENT".equals(m.get("role")))
                .map(m -> String.valueOf(m.get("content"))).reduce((a, b) -> a + "\n" + b).orElse("");
            for (var source : sources(point.get("sources"))) {
                String versionId = (String) source.get("versionId");
                String pointId = (String) source.get("knowledgePointId");
                if (db.find("SELECT id FROM knowledge_point WHERE id=? AND version_id=?", pointId, versionId).isEmpty()) continue;
                byVersion.computeIfAbsent(versionId, key -> new ArrayList<>())
                    .add(new LinkedHashMap<>(Map.of("knowledgePointId", pointId, "result", result)));
                answers.computeIfAbsent(versionId, key -> new StringBuilder("【课程备考对话】"))
                    .append("\n\n").append(point.get("pointText")).append("\n").append(said.isEmpty() ? "（跳过）" : said);
            }
        }
        for (var entry : byVersion.entrySet()) {
            String versionId = entry.getKey();
            String recitation = uuid();
            var completed = db.row("""
                SELECT COALESCE(GREATEST(CURRENT_TIMESTAMP(3),TIMESTAMPADD(MICROSECOND,1000,MAX(completed_at))),
                                CURRENT_TIMESTAMP(3)) AS completed
                FROM recitation WHERE user_id=? AND version_id=? AND state='COMPLETED'
                """, owner, versionId).get("completed");
            String body = answers.get(versionId).toString();
            db.run("""
                INSERT INTO recitation(id,user_id,version_id,mode,body,assessment_started,state,completed_at,exam_session_id)
                VALUES(?,?,?,'EXAM',?,TRUE,'COMPLETED',?,?)
                """, recitation, owner, versionId, body.length() > 60000 ? body.substring(0, 60000) : body, completed, id);
            for (var rating : entry.getValue()) {
                db.run("INSERT INTO self_assessment(recitation_id,knowledge_point_id,version_id,rating) VALUES(?,?,?,?)",
                    recitation, rating.get("knowledgePointId"), versionId, rating.get("result"));
            }
            reviews.apply(recitation, null, entry.getValue());
        }
    }

    private Map<Integer, String> choices(String id, Map<String, Object> input, boolean complete) {
        if (!(input.get("items") instanceof List<?> list) || list.size() > ExamTutor.MAX_POINTS) throw bad("items 数量无效");
        var evaluable = new HashSet<Integer>();
        db.list(POINTS, id).stream().filter(p -> Set.of("ANSWERED", "SKIPPED").contains(p.get("state")))
            .forEach(p -> evaluable.add(((Number) p.get("seq")).intValue()));
        var result = new TreeMap<Integer, String>();
        for (var entry : list) {
            if (!(entry instanceof Map<?, ?> raw)) throw bad("items 格式无效");
            @SuppressWarnings("unchecked") var item = (Map<String, Object>) raw;
            int seq = integer(item, "seq", 1, ExamTutor.MAX_POINTS);
            String grade = choice(item, "result", "MASTERED", "UNSURE", "MISSED");
            if (!evaluable.contains(seq) || result.put(seq, grade) != null) throw bad("items 包含无效知识点");
        }
        if (complete && !result.keySet().equals(evaluable)) {
            throw new ApiProblem(422, "ASSESSMENT_INCOMPLETE", "请为每个已作答的知识点确认结果");
        }
        return result;
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        session(id, false);
        db.run("UPDATE exam_session SET deleted=TRUE WHERE id=? AND user_id=?", id, viewer().id());
        return ok();
    }

    // ---------------------------------------------------------------- helpers

    private record Generated(String text, boolean ai, Map<String, String> source) {}

    /** 调用 EXAM_TURN；未配置、失败、超频或输出不合格时都回退到模板文案，保证对话可继续。 */
    private Generated generate(DifyWorkflow.BusinessAccess access, String courseTitle, String task, int position, int total,
                               ExamTutor.Item item, List<Map<String, Object>> dialogue, String message, Supplier<String> fallback) {
        if (access.available()) {
            try {
                var request = ExamTutor.turnRequest(courseTitle, task, position, total, item,
                    reference(item.versionId(), item.pointText(), ExamTutor.TURN_REFERENCE), dialogue, message);
                var value = limits.run(access.owner(), () -> workflow.run(access, Operation.EXAM_TURN, request));
                var text = value.flatMap(node -> ExamTutor.turnMessage(node, task, item.pointText()));
                if (text.isPresent()) return new Generated(text.get(), true, workflow.usedSource(access));
            } catch (RuntimeException unavailable) {
                // 回退模板，不中断备考；不记录正文。
            }
        }
        return new Generated(fallback.get(), false, null);
    }

    private DifyWorkflow.BusinessAccess access(String owner, String id, Map<String, Object> input) {
        String consent = str(input, "classConsent", 160, false);
        if (!input.containsKey("source")) return defaultAccess(owner, id, consent);
        String source = choice(input, "source", "PERSONAL", "CLASS");
        String classId = "CLASS".equals(source) ? identifier(input, "classId") : null;
        return workflow.explicitAccess(owner, source, classId, id, consent);
    }

    /** 未显式指定来源时沿用学生已选偏好；已授权且启用的班级来源可直接带票据使用。 */
    DifyWorkflow.BusinessAccess defaultAccess(String owner, String id, String consent) {
        var defaults = workflow.assessmentSources(owner, id, true);
        if ("CLASS".equals(defaults.get("source")) && Boolean.TRUE.equals(defaults.get("enabled"))
                && defaults.get("classId") instanceof String classId && defaults.get("classConsent") instanceof String ticket) {
            return workflow.explicitAccess(owner, "CLASS", classId, id, ticket);
        }
        return workflow.businessAccess(owner, null, id, consent);
    }

    private String reference(String versionId, String pointText, int limit) {
        if (!materials.accessible(versionId)) return "";
        var body = db.find("SELECT extracted_text AS text FROM material_version WHERE id=?", versionId)
            .map(row -> (String) row.get("text")).orElse("");
        return ExamTutor.excerpt(body, pointText, limit);
    }

    private List<Map<String, Object>> dialogue(String id, int pointSeq) {
        return db.list("""
            SELECT seq,role,kind,content FROM exam_message WHERE session_id=? AND point_seq=? ORDER BY seq
            """, id, pointSeq);
    }

    private int hintsUsed(String id, int pointSeq) {
        return (int) db.count("SELECT COUNT(*) FROM exam_message WHERE session_id=? AND point_seq=? AND role='TUTOR' AND kind='HINT'",
            id, pointSeq);
    }

    private void message(String id, String role, String kind, Integer pointSeq, String content, boolean ai, String requestId) {
        db.run("""
            INSERT INTO exam_message(session_id,seq,role,kind,point_seq,content,ai_generated,request_id)
            SELECT ?,COALESCE(MAX(seq),0)+1,?,?,?,?,?,? FROM exam_message WHERE session_id=?
            """, id, role, kind, pointSeq, content, ai, requestId, id);
    }

    private Map<String, Object> session(String id, boolean lock) {
        return db.row(SESSION + " WHERE id=? AND user_id=? AND deleted=FALSE" + (lock ? " FOR UPDATE" : ""),
            identifier(id, "id"), viewer().id());
    }

    private static void requireRevision(Map<String, Object> session, Map<String, Object> input) {
        int revision = integer(input, "revision", 1, Integer.MAX_VALUE - 1);
        if (((Number) session.get("revision")).intValue() != revision) throw conflict("会话已在别处更新，请刷新后重试");
    }

    private ExamTutor.Item item(Map<String, Object> row) {
        return new ExamTutor.Item((String) row.get("knowledgePointId"), (String) row.get("versionId"),
            (String) row.get("materialTitle"), (String) row.get("pointText"), sources(row.get("sources")));
    }

    private List<Map<String, Object>> sources(Object value) {
        return value == null ? List.of() : read(value, new TypeReference<List<Map<String, Object>>>() {});
    }

    private <T> T read(Object value, TypeReference<T> type) {
        try { return json.readValue(value.toString(), type); }
        catch (Exception invalid) { throw new IllegalStateException(invalid); }
    }

    private static Map<String, Object> withNotice(Map<String, Object> detail, String notice) {
        if (notice != null) detail.put("notice", notice);
        return detail;
    }
}
