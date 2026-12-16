package cn.zhishi.common;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestIdFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String id = request.getHeader(ApiSupport.REQUEST_ID);
        if (id == null || !id.matches("[A-Za-z0-9._:-]{1,128}")) id = UUID.randomUUID().toString();
        request.setAttribute(ApiSupport.REQUEST_ID, id);
        response.setHeader(ApiSupport.REQUEST_ID, id);
        // A UI/analytics hint only. Never grant permissions based on a user agent.
        String agent = request.getHeader("User-Agent");
        boolean android = agent != null && agent.contains(" ZhishiStudent/") && agent.contains(" (AndroidWebView)");
        request.setAttribute("zhishi.client", android ? "android" : "web");
        chain.doFilter(request, response);
    }
}
