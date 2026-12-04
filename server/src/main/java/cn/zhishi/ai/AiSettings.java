package cn.zhishi.ai;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;

@RestController
@RequestMapping("/api/v1/ai/settings")
public class AiSettings {
    private final AiProviderService settings;
    private final AiRequestLimit limits;
    private final AiSettingsChannel channel;
    private final AiSettingsEnvelope transport;
    private final DifyWorkflow workflow;

    public AiSettings(AiProviderService settings, AiRequestLimit limits, AiSettingsChannel channel,
                      AiSettingsEnvelope transport, DifyWorkflow workflow) {
        this.settings = settings;
        this.limits = limits;
        this.channel = channel;
        this.transport = transport;
        this.workflow = workflow;
    }

    @GetMapping
    public Object get(HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        return status(settings.settings(viewer().id()));
    }

    @PutMapping
    @Transactional
    public Object save(@RequestBody Map<String,Object> input, HttpServletRequest request, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        channel.requireSecure(request);
        return saveFor(viewer().id(), input);
    }

    @PostMapping("/transport")
    @Transactional
    public Object issue(HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String owner = viewer().id();
        return limits.run("settings-transport-issue:" + owner, () -> {
            settings.lockOwner(owner);
            return transport.issue(owner, target(owner));
        });
    }

    @PutMapping(path = "/transport", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    public Object saveProtected(@RequestBody byte[] body, HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String owner = viewer().id();
        return limits.run("settings-transport-save:" + owner, () -> {
            settings.lockOwner(owner);
            return saveFor(owner, transport.open(owner, target(owner), body));
        });
    }

    @DeleteMapping
    @Transactional
    public Object delete(HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String owner = viewer().id();
        var result = settings.delete(owner);
        transport.invalidate(target(owner));
        return status(result);
    }

    @PostMapping("/test")
    public Object test(HttpServletResponse response) {
        AiSettingsChannel.noStore(response);
        String owner = viewer().id();
        boolean available = settings.configured(owner) && limits.run(owner, () -> settings.complete(owner,
            "You are a connection check. Reply with OK.", "Connection check", 32).isPresent());
        return Map.of("available", available);
    }

    private Map<String,Object> saveFor(String owner, Map<String,Object> input) {
        var result = settings.save(owner, input);
        transport.invalidate(target(owner));
        return status(result);
    }

    private Map<String,Object> status(Map<String,Object> settings) {
        var result = new LinkedHashMap<>(settings);
        result.put("workflowReady", workflow.appConfigured());
        return result;
    }

    private static String target(String owner) {
        return "USER:" + owner;
    }
}
