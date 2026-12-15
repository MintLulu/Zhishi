package cn.zhishi.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class AuthAttemptLimit implements WebMvcConfigurer, HandlerInterceptor {
    private final java.util.Set<String> trustedProxies;
    private final int maxAttempts;
    private final Map<String,Integer> counts=new HashMap<>();
    private long minute=-1;

    public AuthAttemptLimit(@Value("${app.auth-attempts-per-minute:60}") int maxAttempts, @Value("${app.trusted-proxies:}") String proxies) {
        if (maxAttempts<1) throw new IllegalArgumentException("auth-attempts-per-minute must be positive");
        this.maxAttempts=maxAttempts;
        this.trustedProxies=java.util.Arrays.stream(proxies.split(",")).map(String::strip)
            .filter(value->!value.isBlank()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/auth/login","/api/v1/auth/register","/api/v1/auth/password-setup",
            "/api/v1/classes/join","/api/v1/images","/api/v1/materials/ocr","/api/v1/materials/extract");
    }

    @Override
    public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
        if (!"POST".equals(request.getMethod())) return true;
        if (allow(clientAddress(request)+":"+RequestPaths.withinContext(request))) return true;
        response.setHeader("Retry-After","60");
        throw new ApiSupport.ApiProblem(429,"TOO_MANY_REQUESTS","请求次数过多，请稍后再试");
    }

    private String clientAddress(HttpServletRequest request) {
        String peer=request.getRemoteAddr();
        if (!trustedProxies.contains(peer)) return peer;
        var headers=Collections.list(request.getHeaders("X-Forwarded-For"));
        if (headers.isEmpty()) return peer;
        String chain=String.join(",",headers);
        if (chain.length()>2048) return peer;
        String[] hops=chain.split(",");
        for (int index=hops.length-1;index>=0;index--) {
            String hop=hops[index].strip();
            if (!hop.matches("[0-9a-fA-F:.]{2,45}")) return peer;
            if (!trustedProxies.contains(hop)) return hop;
        }
        return peer;
    }

    private synchronized boolean allow(String source) {
        long current=System.currentTimeMillis()/60_000;
        if (minute!=current) {
            counts.clear();
            minute=current;
        }
        if (counts.size()>=10_000 && !counts.containsKey(source)) return false;
        int previous=counts.getOrDefault(source,0);
        if (previous>=maxAttempts) return false;
        counts.put(source,previous+1);
        return true;
    }
}
