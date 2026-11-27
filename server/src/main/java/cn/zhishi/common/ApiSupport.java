package cn.zhishi.common;

import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@RestControllerAdvice
public class ApiSupport {
    private static final Logger log = LoggerFactory.getLogger(ApiSupport.class);
    public static final String REQUEST_ID = "X-Request-Id";

    public static class ApiProblem extends RuntimeException {
        public final int status;
        public final String code;
        public final List<Map<String, String>> details;
        public ApiProblem(int status, String code, String message) {
            this(status, code, message, List.of());
        }
        public ApiProblem(int status, String code, String message, List<Map<String, String>> details) {
            super(message);
            this.status = status;
            this.code = code;
            this.details = details;
        }
    }

    public static ApiProblem validation(String field, String reason) {
        return new ApiProblem(400, "VALIDATION_ERROR", "请求参数不合法",
            List.of(Map.of("field", field, "reason", reason)));
    }
    public static ApiProblem unauthenticated(String code, String message) {
        return new ApiProblem(401, code, message);
    }
    public static ApiProblem forbidden(String message) { return new ApiProblem(403, "FORBIDDEN", message); }
    public static ApiProblem notFound() { return new ApiProblem(404, "RESOURCE_NOT_FOUND", "资源不存在"); }
    public static ApiProblem conflict(String code, String message) { return new ApiProblem(409, code, message); }

    public static String requestId() {
        var attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) return UUID.randomUUID().toString();
        Object existing = attrs.getRequest().getAttribute(REQUEST_ID);
        return existing instanceof String id && !id.isBlank() ? id : UUID.randomUUID().toString();
    }

    public static Map<String, Object> ok(Object data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "OK");
        body.put("message", "success");
        body.put("data", data);
        body.put("requestId", requestId());
        return body;
    }

    public static Map<String, Object> error(int status, String code, String message, List<Map<String, String>> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        body.put("data", null);
        if (details != null && !details.isEmpty()) body.put("details", details);
        body.put("requestId", requestId());
        return body;
    }

    @ExceptionHandler(ApiProblem.class)
    ResponseEntity<?> problem(ApiProblem e) {
        return ResponseEntity.status(e.status).body(error(e.status, e.code, e.getMessage(), e.details));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> conflict(DataIntegrityViolationException e) {
        return problem(conflict("ACCOUNT_EXISTS", "账号已存在或当前状态不允许此操作"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception e) {
        log.error("Request failed", e);
        return problem(new ApiProblem(500, "INTERNAL_ERROR", "服务暂时不可用"));
    }
}
