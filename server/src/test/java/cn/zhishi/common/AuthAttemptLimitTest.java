package cn.zhishi.common;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class AuthAttemptLimitTest {
    private MockHttpServletRequest request(String peer,String forwarded) {
        var request=new MockHttpServletRequest("POST","/api/v1/auth/login");
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For",forwarded);
        return request;
    }
    @Test void trustedProxySeparatesClientsAndWalksRightToLeft() {
        var limit=new AuthAttemptLimit(1,"10.0.0.2");
        assertTrue(limit.preHandle(request("10.0.0.2","198.51.100.1"),new MockHttpServletResponse(),null));
        assertTrue(limit.preHandle(request("10.0.0.2","198.51.100.2"),new MockHttpServletResponse(),null));
        var error=assertThrows(ApiSupport.ApiProblem.class,()->limit.preHandle(
            request("10.0.0.2","203.0.113.4, 198.51.100.1"),new MockHttpServletResponse(),null));
        assertEquals(429,error.status);
    }
    @Test void untrustedPeerCannotRotateForwardedHeaders() {
        var limit=new AuthAttemptLimit(1,"10.0.0.2");
        assertTrue(limit.preHandle(request("198.51.100.1","203.0.113.1"),new MockHttpServletResponse(),null));
        assertThrows(ApiSupport.ApiProblem.class,()->limit.preHandle(
            request("198.51.100.1","203.0.113.2"),new MockHttpServletResponse(),null));
    }
}
