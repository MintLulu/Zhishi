package cn.zhishi.common;

import jakarta.servlet.http.HttpServletRequest;

/** 去掉 context-path，得到应用内路径，避免非根部署时白名单和限流键对不上。 */
public final class RequestPaths {
    private RequestPaths() {}

    public static String withinContext(HttpServletRequest request) {
        String servlet = request.getServletPath();
        if (servlet != null && !servlet.isBlank()) {
            String info = request.getPathInfo();
            return info == null || info.isBlank() ? servlet : servlet + info;
        }
        String uri = request.getRequestURI();
        if (uri == null) return "";
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            return uri.substring(context.length());
        }
        return uri;
    }
}
