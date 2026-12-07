package cn.zhishi.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import cn.zhishi.account.CurrentUser;
import java.util.List;
import java.util.Map;
import org.mockito.MockMakers;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AiSettingsSecurityTest {
    @Test
    void oneAttemptBudgetStillAllowsBothStepsOfTheFirstHttpSave() {
        var service = mock(AiProviderService.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        var envelopes = mock(AiSettingsEnvelope.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        var workflow = mock(DifyWorkflow.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        var endpoint = new AiSettings(service, new AiRequestLimit(1), new AiSettingsChannel(false, ""), envelopes, workflow);
        byte[] body = {42};
        var input = Map.<String,Object>of("model", "fixture-model");
        when(envelopes.issue("student", "USER:student")).thenReturn(Map.of("kid", "fixture"));
        when(envelopes.open("student", "USER:student", body)).thenReturn(input);
        when(service.save("student", input)).thenReturn(Map.of("configured", true));

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("student", "STUDENT", "ACTIVE", false), null, List.of()));
        try {
            assertEquals(Map.of("kid", "fixture"), endpoint.issue(new MockHttpServletResponse()));
            assertEquals(Map.of("configured", true, "workflowReady", false),
                endpoint.saveProtected(body, new MockHttpServletResponse()));
            verify(envelopes).invalidate("USER:student");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void trustsOnlyAnExplicitProxyHttpsHeaderOrDirectTls() {
        var endpoint=new AiSettingsChannel(false,"192.0.2.2");
        var request=new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.3");
        request.addHeader("X-Forwarded-Proto","https");
        assertFalse(endpoint.secure(request));
        request.setRemoteAddr("192.0.2.2");
        assertTrue(endpoint.secure(request));
        request.addHeader("X-Forwarded-Proto","http");
        assertFalse(endpoint.secure(request));
        request.setSecure(true);
        assertTrue(endpoint.secure(request));
    }

    @Test
    void loopbackRequiresTheExplicitDevelopmentSwitchAndLocalOrigin() {
        var request=new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        request.setServerName("127.0.0.1");
        assertFalse(new AiSettingsChannel(false,"").secure(request));
        var enabled=new AiSettingsChannel(true,"");
        assertTrue(enabled.secure(request));
        request.addHeader("Origin","http://classroom.example");
        assertFalse(enabled.secure(request));
    }
}
