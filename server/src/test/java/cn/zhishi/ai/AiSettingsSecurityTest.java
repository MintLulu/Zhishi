package cn.zhishi.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AiSettingsSecurityTest {
    @Test
    void trustsOnlyAnExplicitProxyHttpsHeaderOrDirectTls() {
        var endpoint=new AiSettings(mock(AiProviderService.class),new AiRequestLimit(10),false,"192.0.2.2");
        var request=new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.3");
        request.addHeader("X-Forwarded-Proto","https");
        assertFalse(endpoint.secureChannel(request));
        request.setRemoteAddr("192.0.2.2");
        assertTrue(endpoint.secureChannel(request));
        request.addHeader("X-Forwarded-Proto","http");
        assertFalse(endpoint.secureChannel(request));
        request.setSecure(true);
        assertTrue(endpoint.secureChannel(request));
    }

    @Test
    void loopbackRequiresTheExplicitDevelopmentSwitchAndLocalOrigin() {
        var service=mock(AiProviderService.class);
        var limits=new AiRequestLimit(10);
        var request=new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.setServerName("127.0.0.1");
        assertFalse(new AiSettings(service,limits,false,"").secureChannel(request));
        var enabled=new AiSettings(service,limits,true,"");
        assertTrue(enabled.secureChannel(request));
        request.addHeader("Origin","http://classroom.example");
        assertFalse(enabled.secureChannel(request));
    }
}
