package cn.zhishi.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.ApiSupport.ApiProblem;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * AI 设置模块 白盒测试（基本路径法 + TDD 风格）——控制器层。
 *
 * <p>控制器只做「当前登录者取用 + 统一响应包 + 安全通道校验 + 不落明文」。判定点集中在
 * 安全通道（requireSecure）、当前登录者身份（{@code viewer().id()}）与响应包透传。
 *
 * <pre>
 * 端点/方法                              V(G)  独立路径              测试用例
 * AiSettings.get                        1   G1                    getReturnsNoStoreAndWorkflowReady
 * AiSettings.save                       2   S1..S2                saveRequiresSecure、saveDelegatesToCurrentViewer
 * AiSettings.test                       2   T1..T2                testAvailable、testUnavailable
 * AiSettings.delete                     1   D1                    deleteInvalidatesTransport
 * ClassAiSettings.save                  2   CS1..CS2             classSaveRequiresSecure、classSaveDelegates
 * ClassAiSettings.disable               2   CD1..CD2             classDisableRejectsWrongBody、classDisableDelegates
 * ClassAiSettings.setStudentAccess      2   CSA1..CSA2           setStudentAccessRequiresBoolean、setStudentAccessDelegates
 * ClassAiSettings.setDailyLimit         2   CDL1..CDL2           setDailyLimitValidatesKeys、setDailyLimitDelegates
 * </pre>
 */
class AiSettingsControllerTest {
    private static final String OWNER = "student-a";
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final Map<String, Object> INPUT = Map.of("model", "fixture-model");

    private final AiProviderService service = mock(AiProviderService.class);
    private final AiSettingsEnvelope envelopes = mock(AiSettingsEnvelope.class);
    private final DifyWorkflow workflow = mock(DifyWorkflow.class);
    private final AiSettings personal = new AiSettings(service, new AiRequestLimit(10),
        new AiSettingsChannel(false, ""), envelopes, workflow);

    private final ClassAiProviderService classes = mock(ClassAiProviderService.class);
    private final ClassAiSettings clazz = new ClassAiSettings(classes, new AiSettingsChannel(false, ""),
        new AiRequestLimit(10), workflow);

    @BeforeEach
    void login() { auth(OWNER, "STUDENT"); }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 个人 AI 设置 AiSettings ───

    @Test
    @DisplayName("获取 G1：返回 no-store 头 + workflowReady，且仅取当前登录者设置")
    void getReturnsNoStoreAndWorkflowReady() {
        when(service.settings(OWNER)).thenReturn(new LinkedHashMap<>(Map.of("configured", true)));
        when(workflow.appConfigured()).thenReturn(true);

        var response = new MockHttpServletResponse();
        Map<String, Object> body = (Map<String, Object>) personal.get(response);

        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals(true, body.get("configured"));
        assertEquals(true, body.get("workflowReady"));
        verify(service).settings(OWNER);
    }

    @Test
    @DisplayName("保存 S1：非安全通道 → 403 SECURE_CHANNEL_REQUIRED")
    void saveRequiresSecureChannel() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.7");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> personal.save(INPUT, request, new MockHttpServletResponse()));

        assertEquals(403, problem.status);
        assertEquals("SECURE_CHANNEL_REQUIRED", problem.code);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("保存 S2：安全通道 → 以当前登录者保存、失效传输并返回视图")
    void saveDelegatesToCurrentViewer() {
        var request = new MockHttpServletRequest();
        request.setSecure(true);
        when(service.save(OWNER, INPUT)).thenReturn(new LinkedHashMap<>(Map.of("configured", true)));
        when(workflow.appConfigured()).thenReturn(false);

        Map<String, Object> body = (Map<String, Object>) personal.save(INPUT, request, new MockHttpServletResponse());

        assertEquals(true, body.get("configured"));
        assertEquals(false, body.get("workflowReady"));
        verify(service).save(OWNER, INPUT);
        verify(envelopes).invalidate("USER:" + OWNER);
    }

    @Test
    @DisplayName("测试连接 T1：已配置且补全成功 → available=true")
    void testAvailableWhenConfiguredAndCompletes() {
        when(service.configured(OWNER)).thenReturn(true);
        when(service.complete(eq(OWNER), anyString(), anyString(), eq(32))).thenReturn(Optional.of("OK"));

        Map<String, Object> body = (Map<String, Object>) personal.test(new MockHttpServletResponse());

        assertEquals(true, body.get("available"));
        verify(service).complete(eq(OWNER), anyString(), anyString(), eq(32));
    }

    @Test
    @DisplayName("测试连接 T2：未配置 → available=false（短路，不调用补全）")
    void testUnavailableWhenNotConfigured() {
        when(service.configured(OWNER)).thenReturn(false);

        Map<String, Object> body = (Map<String, Object>) personal.test(new MockHttpServletResponse());

        assertEquals(false, body.get("available"));
        verify(service, never()).complete(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("删除 D1：删除当前登录者设置并失效传输")
    void deleteInvalidatesTransport() {
        when(service.delete(OWNER)).thenReturn(new LinkedHashMap<>(Map.of("configured", false)));
        when(workflow.appConfigured()).thenReturn(false);

        Map<String, Object> body = (Map<String, Object>) personal.delete(new MockHttpServletResponse());

        assertEquals(false, body.get("configured"));
        verify(service).delete(OWNER);
        verify(envelopes).invalidate("USER:" + OWNER);
    }

    // ─── 班级 AI 设置 ClassAiSettings ───

    @Test
    @DisplayName("班级保存 CS1：非安全通道 → 403")
    void classSaveRequiresSecureChannel() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.7");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> clazz.save(CID, INPUT, request, new MockHttpServletResponse()));

        assertEquals(403, problem.status);
        assertEquals("SECURE_CHANNEL_REQUIRED", problem.code);
        verifyNoInteractions(classes);
    }

    @Test
    @DisplayName("班级保存 CS2：以当前登录者 + 班级标识 + workflowReady 委托保存")
    void classSaveDelegates() {
        var request = new MockHttpServletRequest();
        request.setSecure(true);
        when(workflow.appConfigured()).thenReturn(true);
        when(classes.save(OWNER, CID, INPUT, true)).thenReturn(new LinkedHashMap<>(Map.of("configured", true)));

        Map<String, Object> body = (Map<String, Object>) clazz.save(CID, INPUT, request, new MockHttpServletResponse());

        assertEquals(true, body.get("configured"));
        verify(classes).save(OWNER, CID, INPUT, true);
    }

    @Test
    @DisplayName("班级停用 CD1：请求体非 {enabled=false} → 400")
    void classDisableRejectsWrongBody() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> clazz.disable(CID, Map.of("enabled", true), new MockHttpServletResponse()));

        assertEquals(400, problem.status);
        assertTrue(problem.getMessage().contains("enabled=false"));
    }

    @Test
    @DisplayName("班级停用 CD2：请求体 {enabled=false} → 委托停用")
    void classDisableDelegates() {
        when(workflow.appConfigured()).thenReturn(true);
        when(classes.disable(OWNER, CID, true)).thenReturn(new LinkedHashMap<>(Map.of("enabled", false)));

        Map<String, Object> body = (Map<String, Object>) clazz.disable(CID, Map.of("enabled", false),
            new MockHttpServletResponse());

        assertEquals(false, body.get("enabled"));
        verify(classes).disable(OWNER, CID, true);
    }

    @Test
    @DisplayName("学生共享 CSA1：studentApiEnabled 非布尔 → 400")
    void setStudentAccessRequiresBoolean() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> clazz.setStudentAccess(CID, Map.of("studentApiEnabled", "yes")));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("学生共享 CSA2：委托设置学生使用权限")
    void setStudentAccessDelegates() {
        when(classes.setStudentAccess(OWNER, CID, true)).thenReturn(Map.of("studentApiEnabled", true));

        assertEquals(Map.of("studentApiEnabled", true), clazz.setStudentAccess(CID, Map.of("studentApiEnabled", true)));

        verify(classes).setStudentAccess(OWNER, CID, true);
    }

    @Test
    @DisplayName("每日限额 CDL1：字段集非仅 dailyLimit → 400")
    void setDailyLimitValidatesKeys() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> clazz.setDailyLimit(CID, Map.of("dailyLimit", 5, "extra", 1), new MockHttpServletResponse()));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("每日限额 CDL2：委托设置每人每日调用上限")
    void setDailyLimitDelegates() {
        when(classes.setDailyLimit(OWNER, CID, 5)).thenReturn(Map.of("dailyLimit", 5));

        assertEquals(Map.of("dailyLimit", 5), clazz.setDailyLimit(CID, Map.of("dailyLimit", 5),
            new MockHttpServletResponse()));

        verify(classes).setDailyLimit(OWNER, CID, 5);
    }
}
