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
        return problem(conflict("CONFLICT", "数据冲突或状态不允许此操作"));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    ResponseEntity<?> upload() { return problem(new ApiProblem(413, "UPLOAD_TOO_LARGE", "文件过大，请检查上传大小限制")); }

    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.bind.ServletRequestBindingException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
        org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    ResponseEntity<?> malformed(Exception error) { return problem(new ApiProblem(400,"VALIDATION_ERROR","请求格式无效")); }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    ResponseEntity<?> missing(Exception error) { return problem(notFound()); }

    @ExceptionHandler(org.springframework.dao.PessimisticLockingFailureException.class)
    ResponseEntity<?> locked(Exception error) { return problem(conflict("CONFLICT","数据正在更新，请重试")); }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    ResponseEntity<?> unsupported(org.springframework.web.HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(405).headers(e.getHeaders()).body(error(405,"METHOD_NOT_ALLOWED","请求方法不受支持",List.of()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception e) {
        var attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        var request = attrs == null ? null : attrs.getRequest();
        log.error("Request failed requestId={} method={} path={}", requestId(),
            request == null ? "-" : request.getMethod(), request == null ? "-" : request.getRequestURI(), e);
        return problem(new ApiProblem(500, "INTERNAL_ERROR", "服务暂时不可用"));
    }
}
