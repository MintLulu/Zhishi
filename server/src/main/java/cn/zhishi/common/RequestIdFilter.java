package cn.zhishi.common;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(0)
public class RequestIdFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String id = request.getHeader(ApiSupport.REQUEST_ID);
        if (id == null || id.isBlank()) id = UUID.randomUUID().toString();
        request.setAttribute(ApiSupport.REQUEST_ID, id);
        response.setHeader(ApiSupport.REQUEST_ID, id);
        chain.doFilter(request, response);
    }
}
