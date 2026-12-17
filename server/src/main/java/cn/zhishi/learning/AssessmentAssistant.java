package cn.zhishi.learning;

import cn.zhishi.ai.AiRequestLimit;
import cn.zhishi.ai.DifyWorkflow;
import cn.zhishi.ai.DifyWorkflow.Operation;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1/recitations/{id}")
public class AssessmentAssistant {
    private final Recitations recitations;
    private final Materials materials;
    private final DifyWorkflow workflow;
    private final AiRequestLimit limits;

    public AssessmentAssistant(Recitations recitations, Materials materials, DifyWorkflow workflow,
                               AiRequestLimit limits) {
        this.recitations = recitations;
        this.materials = materials;
        this.workflow = workflow;
        this.limits = limits;
    }

    @PostMapping("/preassessment")
    public Object preassessment(@PathVariable String id, @RequestBody Map<String, Object> input) {
        int revision = integer(input, "revision", 1, Integer.MAX_VALUE - 1);
        var draft = assessmentDraft(id, revision);
        var points = materials.pointRows((String) draft.get("versionId"));
        String owner = viewer().id();
        var access = access(owner,draft,id,input);
        if (!access.available()) return unavailableAccess(access, revision, true, "AI 预评尚未配置，可继续手选");
        var usedSource = workflow.usedSource(access);
        var result = runWorkflow(access, Operation.PREASSESS, request(draft, points));
        assessmentDraft(id, revision);
        if (result.isEmpty() || !result.get().path("items").isArray()) {
            return unavailable(revision, true, "AI 预评暂不可用，可重试或继续手选");
        }
        var passages = "HINT".equals(draft.get("mode"))
            ? Map.of("HINT", content(draft, "body"))
            : Map.of("INDEPENDENT", content(draft, "body"), "SUPPLEMENT", content(draft, "supplementBody"));
        var suggestions = AssessmentWorkflowContract.suggestions(result.get(), points, passages);
        var ratings = new ArrayList<>(suggestions.ratings());
        if (!ratings.isEmpty()) {
            var graded = new java.util.HashSet<String>();
            for (var item : ratings) graded.add(item.get("knowledgePointId"));
            for (var point : points) {
                String pointId = (String) point.get("id");
                if (graded.add(pointId)) {
                    var fallback = new LinkedHashMap<String, String>();
                    fallback.put("knowledgePointId", pointId);
                    fallback.put("result", "MISSED");
                    fallback.put("reason", "复述中未涉及该知识点，默认记为遗漏。");
                    fallback.put("source", "NOT_FOUND");
                    fallback.put("quote", "");
                    ratings.add(fallback);
                }
            }
        }
        var answer=new LinkedHashMap<String,Object>();
        answer.put("available",true);
        answer.put("usedSource",usedSource);
        answer.put("revision",revision);
        answer.put("items",ratings);
        if (!suggestions.comments().isEmpty()) answer.put("comments",suggestions.comments());
        var feedback=result.get().path("feedback");
        if (feedback.isTextual() && !feedback.asText().isBlank() && feedback.asText().length()<=2000) {
            answer.put("feedback",feedback.asText());
        }
        var followups=new ArrayList<String>();
        if (result.get().path("followups").isArray()) {
            for (var prompt : result.get().path("followups")) {
                var question=prompt.path("question");
                if (question.isTextual() && !question.asText().isBlank() && question.asText().length()<=1000) {
                    followups.add(question.asText());
                }
                if (followups.size()==5) break;
            }
        }
        if (ratings.isEmpty() && suggestions.comments().isEmpty()
                && !answer.containsKey("feedback") && followups.isEmpty()) {
            return unavailable(revision,true,"本次未取得有效评语，已保留上次结果，可继续手选");
        }
        recitations.savePreassessment(id,revision,answer,followups);
        return answer;
    }

    @PostMapping("/assessment-chat")
    public Object chat(@PathVariable String id, @RequestBody Map<String, Object> input) {
        int revision = integer(input, "revision", 1, Integer.MAX_VALUE - 1);
        var draft = assessmentDraft(id, revision);
        var points = materials.pointRows((String) draft.get("versionId"));
        String message = str(input, "message", 2000, true);
        String target = input.containsKey("targetKnowledgePointId") ? identifier(input, "targetKnowledgePointId") : null;
        if (target != null && points.stream().noneMatch(point -> target.equals(point.get("id")))) {
            throw bad("知识点不属于当前版本");
        }
        var selections = Recitations.assessmentChoices(points, input.get("selections"));
        var scope = AssessmentWorkflowContract.chatScope(message, target, points);
        String owner = viewer().id();
        var access = access(owner,draft,id,input);
        if (!access.available()) return unavailableAccess(access, revision, false, "AI 对话尚未配置，可继续手选");

        var request = request(draft, points);
        request.put("message", message);
        request.put("selections", selectionItems(selections, scope.target()));
        request.put("allowedAction", scope.action());
        if (scope.target() != null) request.put("targetKnowledgePointId", scope.target());
        if (scope.result() != null) request.put("requestedResult", scope.result());
        var usedSource = workflow.usedSource(access);
        var result = runWorkflow(access, Operation.CHAT, request)
            .flatMap(reply -> AssessmentWorkflowContract.chatReply(reply, scope));
        assessmentDraft(id, revision);
        if (result.isEmpty()) return unavailable(revision, false, "AI 对话暂不可用，可重试或继续手选");
        var reply = new LinkedHashMap<String, Object>(result.get());
        reply.put("available", true);
        reply.put("usedSource",usedSource);
        reply.put("revision", revision);
        var transcript=new LinkedHashMap<String,Object>(result.get());
        transcript.put("question",message);
        transcript.put("usedSource",usedSource);
        if (scope.target()!=null) transcript.put("requestedKnowledgePointId",scope.target());
        recitations.saveAssessmentChat(id,revision,transcript);
        return reply;
    }

    private DifyWorkflow.BusinessAccess access(String owner, Map<String,Object> draft, String id, Map<String,Object> input) {
        String consent=str(input,"classConsent",160,false);
        if (!input.containsKey("source")) {
            return workflow.businessAccess(owner,(String)draft.get("classId"),id,consent);
        }
        String source=choice(input,"source","PERSONAL","CLASS");
        String classId="CLASS".equals(source)?identifier(input,"classId"):null;
        return workflow.explicitAccess(owner,source,classId,id,consent);
    }

    private Optional<JsonNode> runWorkflow(DifyWorkflow.BusinessAccess access, Operation operation, Map<String, Object> request) {
        return limits.run(access.owner(), () -> workflow.run(access, operation, request));
    }

    private Map<String, Object> assessmentDraft(String id, int revision) {
        var record = recitations.detail(id);
        if (Boolean.FALSE.equals(record.get("materialAccessible"))) throw missing();
        if (!Recitations.F3_FLOW.equals(record.get("flow")) || !"ASSESS".equals(record.get("stage"))) {
            throw conflict("请在新版复述的自评阶段使用 AI");
        }
        if (revision != ((Number) record.get("revision")).intValue()) {
            throw new cn.zhishi.common.ApiSupport.ApiProblem(409, "REVISION_CONFLICT", "草稿已更新，请重新载入后继续");
        }
        return record;
    }

    private static Map<String, Object> request(Map<String, Object> draft,
                                               List<Map<String, Object>> points) {
        var input = new LinkedHashMap<String, Object>();
        input.put("mode", draft.get("mode"));
        input.put("reference", referenceExcerpt(content(draft, "content")));
        input.put("points", points.stream().map(point -> Map.of(
            "knowledgePointId", point.get("id"), "pointText", point.get("pointText"))).toList());
        if ("HINT".equals(draft.get("mode"))) {
            input.put("hintBody", content(draft, "body"));
        } else {
            input.put("independentBody", content(draft, "body"));
            input.put("supplementBody", content(draft, "supplementBody"));
        }
        return input;
    }

    private static List<Map<String, String>> selectionItems(Map<String, String> selections, String target) {
        var items = new ArrayList<Map<String, String>>();
        selections.forEach((id, result) -> {
            if (target == null || target.equals(id)) items.add(Map.of("knowledgePointId", id, "result", result));
        });
        return items;
    }

    private static String referenceExcerpt(String reference) {
        int length = Math.min(reference.length(), 12000);
        if (length < reference.length() && Character.isHighSurrogate(reference.charAt(length - 1))) length--;
        return reference.substring(0, length);
    }

    private static String content(Map<String, Object> draft, String field) {
        return Objects.toString(draft.get(field), "");
    }

    private static Map<String,Object> unavailableAccess(DifyWorkflow.BusinessAccess access, int revision,
                                                         boolean preassessment, String unconfigured) {
        if (!access.refreshAiSource()) return unavailable(revision, preassessment, unconfigured);
        var response = new LinkedHashMap<>(unavailable(revision, preassessment, "AI 来源已变更，请核对后重试，也可继续手选"));
        response.put("refreshAiSource", true);
        return response;
    }

    private static Map<String, Object> unavailable(int revision, boolean preassessment, String message) {
        if (preassessment) return Map.of("available", false, "revision", revision, "message", message, "items", List.of());
        return Map.of("available", false, "revision", revision, "message", message);
    }
}
