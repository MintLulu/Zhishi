package cn.zhishi.ai;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;

@RestController
@RequestMapping("/api/v1/admin/classes/{classId}/ai")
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

    @GetMapping("/settings")
    Object get(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        return classes.settings(viewer().id(), identifier(classId, "classId"), workflow.appConfigured());
    }

    @PutMapping("/settings")
    Object save(@PathVariable String classId, @RequestBody Map<String,Object> input,
                HttpServletRequest request, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        channel.requireSecure(request);
        return classes.save(viewer().id(), identifier(classId, "classId"), input, workflow.appConfigured());
    }

    @PostMapping("/settings/transport")
    Object issue(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String actor = viewer().id();
        return limits.run("settings-transport-issue:" + actor, () -> classes.issue(actor, identifier(classId, "classId")));
    }

    @PutMapping(path = "/settings/transport", consumes = MediaType.APPLICATION_JSON_VALUE)
    Object saveSealed(@PathVariable String classId, @RequestBody byte[] wrapper, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String actor = viewer().id();
        return limits.run("settings-transport-save:" + actor,
            () -> classes.saveSealed(actor, identifier(classId, "classId"), wrapper, workflow.appConfigured()));
    }

    @PatchMapping("/settings")
    Object disable(@PathVariable String classId, @RequestBody Map<String,Object> input, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        if (!Map.of("enabled", false).equals(input)) throw bad("停用请求需要 enabled=false");
        return classes.disable(viewer().id(), identifier(classId, "classId"), workflow.appConfigured());
    }

    @GetMapping("/daily-usage")
    Object dailyUsage(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        return classes.dailyUsage(viewer().id(),identifier(classId,"classId"));
    }

    @PutMapping("/daily-usage")
    Object setDailyLimit(@PathVariable String classId, @RequestBody Map<String,Object> input, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        if (!input.keySet().equals(java.util.Set.of("dailyLimit"))) throw bad("请提供每人每日调用上限");
        Integer limit = input.get("dailyLimit")==null ? null : integer(input,"dailyLimit",1,10000);
        return classes.setDailyLimit(viewer().id(),identifier(classId,"classId"),limit);
    }

    @GetMapping("/student-access")
    Object studentAccess(@PathVariable String classId) {
        return classes.studentAccess(viewer().id(),identifier(classId,"classId"));
    }

    @PutMapping("/student-access")
    Object setStudentAccess(@PathVariable String classId, @RequestBody Map<String,Object> input) {
        if (!(input.get("studentApiEnabled") instanceof Boolean enabled)) throw bad("请提供学生使用权限");
        return classes.setStudentAccess(viewer().id(),identifier(classId,"classId"),enabled);
    }

    @DeleteMapping("/settings")
    Object delete(@PathVariable String classId, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        return classes.delete(viewer().id(), identifier(classId, "classId"), workflow.appConfigured());
    }
}
