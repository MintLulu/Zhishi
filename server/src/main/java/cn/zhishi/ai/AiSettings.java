package cn.zhishi.ai;

import static cn.zhishi.account.Security.viewer;
import cn.zhishi.common.ApiSupport.ApiProblem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai/settings")
public class AiSettings {
    private static final Set<String> LOOPBACK=Set.of("localhost","127.0.0.1","::1","[::1]","0:0:0:0:0:0:0:1");
    private final AiProviderService settings;
    private final AiRequestLimit limits;
    private final boolean loopbackHttp;
    private final Set<String> proxies;

    public AiSettings(
        AiProviderService settings,AiRequestLimit limits,
        @Value("${app.ai-allow-loopback-http:false}") boolean loopbackHttp,
        @Value("${app.trusted-proxies:}") String proxies
    ) {
        this.settings=settings;
        this.limits=limits;
        this.loopbackHttp=loopbackHttp;
        this.proxies=Arrays.stream(proxies.split(",")).map(String::strip)
            .filter(part->!part.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    @GetMapping
    public Object get(HttpServletResponse response) {
        noStore(response);
        return settings.settings(viewer().id());
    }

    @PutMapping
    public Object save(@RequestBody Map<String,Object> input,HttpServletRequest request,HttpServletResponse response) {
        noStore(response);
        if (!secureChannel(request)) throw new ApiProblem(403,"SECURE_CHANNEL_REQUIRED","请在 HTTPS 或本机测试环境保存 API Key");
        return settings.save(viewer().id(),input);
    }

    @DeleteMapping
    public Object delete(HttpServletResponse response) {
        noStore(response);
        return settings.delete(viewer().id());
    }

    @PostMapping("/test")
    public Object test(HttpServletResponse response) {
        noStore(response);
        String owner=viewer().id();
        boolean available=settings.configured(owner) && limits.run(owner,()->settings.complete(owner,
            "You are a connection check. Reply with OK.", "Connection check",32).isPresent());
        return Map.of("available",available);
    }

    boolean secureChannel(HttpServletRequest request) {
        if (request.isSecure()) return true;
        String peer=request.getRemoteAddr();
        if (proxies.contains(peer) &&
            Collections.list(request.getHeaders("X-Forwarded-Proto")).equals(java.util.List.of("https"))) return true;
        if (!loopbackHttp || !local(peer) || !local(request.getServerName())) return false;
        String origin=request.getHeader("Origin");
        if (origin==null) return true;
        try {
            return local(URI.create(origin).getHost());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean local(String name) {
        return name!=null && LOOPBACK.contains(name.toLowerCase(Locale.ROOT));
    }

    private static void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
    }
}
