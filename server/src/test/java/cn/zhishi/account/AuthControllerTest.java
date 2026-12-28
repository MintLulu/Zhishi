package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.common.ApiSupport.ApiProblem;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * AuthController 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>控制器只做「参数透传 + 统一响应包」，判定点集中在 Bearer 头解析与 {@link AuthController#current()}。
 *
 * <pre>
 * 端点/方法        V(G)  独立路径                测试用例
 * register            1  返回 201 + 统一响应包    registerReturnsCreated
 * login               1  返回统一响应包            loginReturnsEnvelope
 * passwordSetup       1  返回统一响应包            passwordSetupReturnsEnvelope
 * refresh             1  返回统一响应包            refreshReturnsEnvelope
 * logout              2  Bearer 解析 / 其它忽略    logoutParsesBearerToken
 * me                  2  已登录 / 未登录           meReturnsCurrentUser、meRejectsWhenNotAuthenticated
 * current()           2  是/非 CurrentUser         currentReturnsUserOrRejects
 * </pre>
 */
class AuthControllerTest {
    private static final String UID = "00000000-0000-0000-0000-000000000001";
    private final AuthService auth = mock(AuthService.class);
    private final AuthController controller = new AuthController(auth);

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    @DisplayName("注册端点：返回 201 与统一响应包")
    void registerReturnsCreated() {
        when(auth.register(anyMap())).thenReturn(Map.of("accepted", true));

        ResponseEntity<?> response = controller.register(Map.of("account", "student1", "password", "ValidPass123!"));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertEquals("OK", body.get("code"));
    }

    @Test
    @DisplayName("登录端点：返回统一响应包")
    void loginReturnsEnvelope() {
        when(auth.login(anyMap())).thenReturn(Map.of("tokenType", "Bearer"));

        Map<String, Object> body = controller.login(Map.of("account", "student1", "password", "ValidPass123!"));

        assertEquals("OK", body.get("code"));
    }

    @Test
    @DisplayName("初始密码设置端点：返回统一响应包")
    void passwordSetupReturnsEnvelope() {
        when(auth.completeSetup(anyMap())).thenReturn(Map.of("accepted", true));

        Map<String, Object> body = controller.passwordSetup(Map.of(
            "account", "student1", "setupToken", "t", "newPassword", "NewPass123!"));

        assertEquals("OK", body.get("code"));
    }

    @Test
    @DisplayName("刷新端点：返回统一响应包")
    void refreshReturnsEnvelope() {
        when(auth.refresh(anyMap())).thenReturn(Map.of("tokenType", "Bearer"));

        Map<String, Object> body = controller.refresh(Map.of("refreshToken", "refresh-token"));

        assertEquals("OK", body.get("code"));
    }

    @Test
    @DisplayName("注销端点：解析 Bearer 令牌（忽略大小写与空白），并忽略其它头")
    void logoutParsesBearerToken() {
        controller.logout("Bearer abc123");
        controller.logout("bearer   abc123  ");
        controller.logout("Basic xyz");
        controller.logout("");

        verify(auth, times(2)).logout("abc123");
    }

    @Test
    @DisplayName("me 端点：从登录上下文返回本人身份")
    void meReturnsCurrentUser() {
        current("STUDENT");
        when(auth.me(UID)).thenReturn(Map.of("role", "STUDENT"));

        Map<String, Object> body = controller.me();

        assertEquals("OK", body.get("code"));
        verify(auth).me(UID);
    }

    @Test
    @DisplayName("me 端点：未登录（非 CurrentUser 主体）→ 401 UNAUTHENTICATED")
    void meRejectsWhenNotAuthenticated() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("some-principal", null, List.of()));

        ApiProblem problem = assertThrows(ApiProblem.class, controller::me);

        assertEquals(401, problem.status);
        assertEquals("UNAUTHENTICATED", problem.code);
    }

    @Test
    @DisplayName("current()：CurrentUser 主体返回本人，否则拒绝")
    void currentReturnsUserOrRejects() {
        CurrentUser user = new CurrentUser(UID, "STUDENT", "ACTIVE", false);
        current("STUDENT", user);
        assertEquals(UID, AuthController.current().id());

        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("other", null, List.of()));
        ApiProblem problem = assertThrows(ApiProblem.class, AuthController::current);
        assertEquals(401, problem.status);
        assertEquals("UNAUTHENTICATED", problem.code);
    }

    private void current(String role) {
        current(role, new CurrentUser(UID, role, "ACTIVE", false));
    }

    private void current(String role, CurrentUser user) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }
}
