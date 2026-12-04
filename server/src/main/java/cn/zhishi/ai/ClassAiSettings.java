package cn.zhishi.ai;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1/admin/classes/{classId}/ai/settings")
class ClassAiSettings {
    private final ClassAiProviderService classes;
    private final AiSettingsChannel channel;
    private final AiRequestLimit limits;
    private final DifyWorkflow workflow;

    ClassAiSettings(ClassAiProviderService classes, AiSettingsChannel channel, AiRequestLimit limits, DifyWorkflow workflow) {
        this.classes = classes;
        this.channel = channel;
        this.limits = limits;
        this.workflow = workflow;
    }

    @GetMapping
    Object get(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        return classes.settings(viewer().id(), identifier(classId, "classId"), workflow.appConfigured());
    }

    @PutMapping
    Object save(@PathVariable String classId, @RequestBody Map<String,Object> input,
                HttpServletRequest request, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        channel.requireSecure(request);
        return classes.save(viewer().id(), identifier(classId, "classId"), input, workflow.appConfigured());
    }

    @PostMapping("/transport")
    Object issue(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String actor = viewer().id();
        return limits.run("settings-transport-issue:" + actor, () -> classes.issue(actor, identifier(classId, "classId")));
    }

    @PutMapping(path = "/transport", consumes = MediaType.APPLICATION_JSON_VALUE)
    Object saveSealed(@PathVariable String classId, @RequestBody byte[] wrapper, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String actor = viewer().id();
        return limits.run("settings-transport-save:" + actor,
            () -> classes.saveSealed(actor, identifier(classId, "classId"), wrapper, workflow.appConfigured()));
    }

    @PatchMapping
    Object disable(@PathVariable String classId, @RequestBody Map<String,Object> input, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        if (!Map.of("enabled", false).equals(input)) throw bad("停用请求需要 enabled=false");
        return classes.disable(viewer().id(), identifier(classId, "classId"), workflow.appConfigured());
    }

    @DeleteMapping
    Object delete(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        return classes.delete(viewer().id(), identifier(classId, "classId"), workflow.appConfigured());
    }
}
