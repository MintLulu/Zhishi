package cn.zhishi.ai;

import cn.zhishi.learning.Recitations;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.conflict;
import static cn.zhishi.core.Api.choice;
import static cn.zhishi.core.Api.missing;
import static cn.zhishi.core.Api.identifier;
import static cn.zhishi.core.Api.str;

@RestController
@RequestMapping("/api/v1")
public class Suggestions {
    private static final int MAX_TEXT_CHARS = 8000;
    private static final int MAX_POINTS = 30;
    private static final int MAX_POINT_CHARS = 300;
    private final Recitations recitations;
    private final DifyWorkflow workflow;
    private final AiRequestLimit limits;

    public Suggestions(Recitations recitations, DifyWorkflow workflow, AiRequestLimit limits) {
        this.recitations = recitations;
        this.workflow = workflow;
        this.limits = limits;
    }

    @GetMapping("/ai")
    public Object status(@RequestParam(required=false) String recitationId) {
        if (recitationId != null) {
            var record = recitations.detail(identifier(recitationId, "recitationId"));
            if ("F3_V02".equals(record.get("flow"))) {
                return workflow.assessmentSources(viewer().id(),recitationId,Boolean.TRUE.equals(record.get("materialAccessible")));
            }
            return workflow.source(viewer().id(), (String) record.get("classId"), recitationId);
        }
        return Map.of("enabled", workflow.configured(viewer().id()));
    }

    @GetMapping("/recitations/{id}/ai-source")
    public Object assessmentSource(@PathVariable String id) {
        return status(id);
    }

    @GetMapping("/ai/source-preference")
    public Object sourcePreference() {
        return workflow.preference(viewer().id());
    }

    @PutMapping("/ai/source-preference")
    public Object sourcePreference(@RequestBody Map<String,Object> input) {
        String source=choice(input,"source","PERSONAL","CLASS");
        String classId="CLASS".equals(source)?identifier(input,"classId"):null;
        return workflow.setPreference(viewer().id(),source,classId);
    }

    @PostMapping({"/ai/recitations/{id}", "/recitations/{id}/agent"})
    public Object suggest(@PathVariable String id, @RequestBody(required=false) Map<String,Object> input) {
        var record = recitations.detail(id);
        if (Boolean.FALSE.equals(record.get("materialAccessible"))) throw missing();
        if ("F3_V02".equals(record.get("flow"))) throw conflict("新版复述请使用逐点预评");
        String owner = viewer().id();
        String consent = input == null ? "" : str(input, "classConsent", 160, false);
        var access = workflow.businessAccess(owner, (String) record.get("classId"), id, consent);
        if (access.refreshAiSource()) {
            return Map.of("available", false, "refreshAiSource", true, "message", "AI 来源已变更，请核对后重试，也可继续手选");
        }
        if (!access.available()) return Map.of("available", false, "message", "请在设置中配置 AI，可继续自评");
        if ("DRAFT".equals(record.get("stage"))) throw conflict("请先结束复述");
        return limits.run(owner, () -> requestSuggestion(access, id, record));
    }

    private Map<String, Object> requestSuggestion(DifyWorkflow.BusinessAccess access, String id, Map<String, Object> record) {
        List<?> rawPoints = record.get("points") instanceof List<?> list ? list : List.of();
        List<String> points = rawPoints.stream().limit(MAX_POINTS)
            .map(point -> clip(Objects.toString(point, ""), MAX_POINT_CHARS)).toList();
        String recitation = clip(Objects.toString(record.get("text"), ""), MAX_TEXT_CHARS);
        var result = workflow.run(access, DifyWorkflow.Operation.SUGGEST, Map.of(
            "points", points, "recitation", recitation));
        if (result.isPresent()) {
            var current = recitations.detail(id);
            for (String field : List.of("revision", "stage", "text", "points")) {
                if (!Objects.equals(record.get(field), current.get(field))) {
                    throw conflict("复述已更新，请重新获取 AI 建议");
                }
            }
            return Map.of("available", true, "suggestion", result.get().path("suggestion").textValue());
        }
        return Map.of("available", false, "message", "AI 建议暂不可用，可继续自评");
    }

    private static String clip(String value, int maximum) {
        if (value.length() <= maximum) return value;
        int end = Character.isHighSurrogate(value.charAt(maximum - 1)) ? maximum - 1 : maximum;
        return value.substring(0, end);
    }
}
