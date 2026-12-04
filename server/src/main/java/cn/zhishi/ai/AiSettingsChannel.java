package cn.zhishi.ai;

import cn.zhishi.common.ApiSupport.ApiProblem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class AiSettingsChannel {
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "::1", "[::1]", "0:0:0:0:0:0:0:1");
    private final boolean loopbackHttp;
    private final Set<String> proxies;

    AiSettingsChannel(@Value("${app.ai-allow-loopback-http:false}") boolean loopbackHttp,
                      @Value("${app.trusted-proxies:}") String proxies) {
        this.loopbackHttp = loopbackHttp;
        this.proxies = Arrays.stream(proxies.split(",")).map(String::strip)
            .filter(part -> !part.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    void requireSecure(HttpServletRequest request) {
        if (!secure(request)) {
            throw new ApiProblem(403, "SECURE_CHANNEL_REQUIRED", "公共 HTTP 请通过网页加密提交 AI 设置");
        }
    }

    boolean secure(HttpServletRequest request) {
        if (request.isSecure()) return true;
        String peer = request.getRemoteAddr();
        if (proxies.contains(peer)
                && Collections.list(request.getHeaders("X-Forwarded-Proto")).equals(List.of("https"))) return true;
        if (!loopbackHttp || !local(peer) || !local(request.getServerName())) return false;
        String origin = request.getHeader("Origin");
        if (origin == null) return true;
        try {
            return local(URI.create(origin).getHost());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    private static boolean local(String name) {
        return name != null && LOOPBACK.contains(name.toLowerCase(Locale.ROOT));
    }
}
