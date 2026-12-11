package cn.zhishi.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class RequestPathsTest {
    @Test
    void stripsContextPathWhenServletPathIsBlank() {
        var request = new MockHttpServletRequest("PUT", "/zhishi/api/v1/auth/password");
        request.setContextPath("/zhishi");
        request.setServletPath("");
        request.setRequestURI("/zhishi/api/v1/auth/password");
        assertEquals("/api/v1/auth/password", RequestPaths.withinContext(request));
    }

    @Test
    void prefersServletPathWithoutContextPrefix() {
        var request = new MockHttpServletRequest("PUT", "/api/v1/auth/password");
        request.setContextPath("/zhishi");
        request.setServletPath("/api/v1/auth/password");
        request.setRequestURI("/zhishi/api/v1/auth/password");
        assertEquals("/api/v1/auth/password", RequestPaths.withinContext(request));
    }
}
