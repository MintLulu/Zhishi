package cn.zhishi.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

@RestControllerAdvice
public class EnvelopeAdvice implements ResponseBodyAdvice<Object> {
    private final ObjectMapper json;

    public EnvelopeAdvice(ObjectMapper json) { this.json=json; }

    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType type,
                                  Class<? extends HttpMessageConverter<?>> converter,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        String path=request.getURI().getPath();
        if (!path.startsWith("/api/v1/") || path.equals("/api/v1/health") || path.equals("/api/v1/ready")
                || !MediaType.APPLICATION_JSON.isCompatibleWith(type) || body==null) return body;
        if (body instanceof Map<?,?> map && map.containsKey("code") && map.containsKey("requestId")) return body;
        // A JsonNode avoids applying a controller's declared Map<String,String> type to the envelope.
        return json.valueToTree(ApiSupport.ok(body));
    }
}
