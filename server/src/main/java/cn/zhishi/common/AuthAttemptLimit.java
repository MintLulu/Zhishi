package cn.zhishi.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class AuthAttemptLimit implements WebMvcConfigurer, HandlerInterceptor {
    private final int maxAttempts;
    private final Map<String,Integer> counts=new HashMap<>();
    private long minute=-1;

    public AuthAttemptLimit(@Value("${app.auth-attempts-per-minute:60}") int maxAttempts) {
        if (maxAttempts<1) throw new IllegalArgumentException("auth-attempts-per-minute must be positive");
        this.maxAttempts=maxAttempts;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/auth/login","/api/v1/auth/register","/api/v1/classes/join");
    }

    @Override
    public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
        if (!"POST".equals(request.getMethod())) return true;
        if (allow(request.getRemoteAddr()+":"+request.getRequestURI())) return true;
        response.setHeader("Retry-After","60");
        throw new ApiSupport.ApiProblem(429,"TOO_MANY_REQUESTS","请求次数过多，请稍后再试");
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
