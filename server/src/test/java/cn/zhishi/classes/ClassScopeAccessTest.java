package cn.zhishi.classes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/**
 * 学生入班——班级作用域 {@link ClassScope} 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑需求「学生只能查看已加入且具有访问权限的班级数据」「通过班级选择器（X-Class-Id 头）切换当前班级」
 * 「失去班级访问资格后应清除相关页面缓存和选中状态」。判定点集中在 {@code membership}/{@code require}/
 * {@code requireReadable} 与拦截器 {@code preHandle} 的选中/授权逻辑。
 *
 * <pre>
 * 模块                    V(G)  独立路径                测试用例
 * membership（permits）      4  P1..P4                 permits* (4)
 * require                    2  R1..R2                 require* (2)
 * requireReadable            2  RD1..RD2               requireReadable* (2)
 * selectedClass/currentClass 2  CC1..CC2               currentClass* (2)
 * 拦截器 preHandle           6  I1..I6                 selector* (6)
 * </pre>
 */
class ClassScopeAccessTest {
    private static final String UID = "00000000-0000-0000-0000-000000000001";
    private static final String CID = "00000000-0000-0000-0000-000000000010";

    private final Store db = mock(Store.class);
    private final ClassScope scope = new ClassScope(db);

    @BeforeEach
    void setup() { auth("STUDENT"); }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void auth(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, role, "ACTIVE", false), null, List.of()));
    }

    private HandlerInterceptor interceptor() {
        var registry = new InterceptorRegistry();
        scope.addInterceptors(registry);
        @SuppressWarnings("unchecked")
        var interceptors = (List<HandlerInterceptor>) ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        return interceptors.getFirst();
    }

    // ─── 权限判定 membership：V(G)=4（空 ID / 管理员 / 教师 / 学生） ───

    @Test
    @DisplayName("权限 P1：班级 ID 为空 → 无访问权限")
    void permitsRejectsBlankId() {
        assertFalse(scope.permits(new CurrentUser(UID, "STUDENT", "ACTIVE", false), null));
        assertFalse(scope.permits(new CurrentUser(UID, "STUDENT", "ACTIVE", false), "   "));
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("权限 P2：管理员对 ACTIVE 班级有权限（无需成员关系）")
    void permitsAllowsAdminOnActiveClass() {
        when(db.find(contains("status='ACTIVE'"), eq(CID))).thenReturn(Optional.of(Map.of("id", CID)));

        assertTrue(scope.permits(new CurrentUser(UID, "ADMIN", "ACTIVE", false), CID));
        // 管理员路径不看成员关系
        verify(db, never()).find(contains("JOIN class_membership"), eq(CID), eq(UID));
    }

    @Test
    @DisplayName("权限 P3：学生/教师对已加入且 ACTIVE 的班级有权限")
    void permitsAllowsActiveMember() {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", CID)));

        assertTrue(scope.permits(new CurrentUser(UID, "STUDENT", "ACTIVE", false), CID));
        assertTrue(scope.permits(new CurrentUser(UID, "TEACHER", "ACTIVE", false), CID));
    }

    @Test
    @DisplayName("权限 P4：未加入或成员关系/班级失效 → 无访问权限")
    void permitsRejectsNonMemberOrInactive() {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID))).thenReturn(Optional.empty());

        assertFalse(scope.permits(new CurrentUser(UID, "STUDENT", "ACTIVE", false), CID));
        assertFalse(scope.permits(new CurrentUser(UID, "TEACHER", "ACTIVE", false), CID));
    }

    // ─── 访问校验 require：V(G)=2 ───

    @Test
    @DisplayName("访问校验 R1：有权限 → 不抛异常")
    void requireAllowsAuthorizedUser() {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", CID)));

        assertDoesNotThrow(() -> scope.require(CID));
    }

    @Test
    @DisplayName("访问校验 R2：失去访问资格 → 403 CLASS_ACCESS_DENIED")
    void requireRejectsUnauthorized() {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> scope.require(CID));
        assertEquals(403, problem.status);
        assertEquals("CLASS_ACCESS_DENIED", problem.code);
        assertEquals("没有该班级的访问权限", problem.getMessage());
    }

    // ─── 可读校验 requireReadable：V(G)=2 ───

    @Test
    @DisplayName("可读校验 RD1：管理员可读未删除班级（含停用班），不落入成员关系校验")
    void requireReadableAllowsAdminOnDisabled() {
        auth("ADMIN");
        when(db.find(contains("status<>'DELETED'"), eq(CID))).thenReturn(Optional.of(Map.of("id", CID)));

        assertDoesNotThrow(() -> scope.requireReadable(CID));
        verify(db, never()).find(contains("status='ACTIVE'"), eq(CID));
    }

    @Test
    @DisplayName("可读校验 RD2：非管理员（或已删除班）回落到 require 校验")
    void requireReadableFallsBackToRequire() {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> scope.requireReadable(CID));
        assertEquals(403, problem.status);
        assertEquals("CLASS_ACCESS_DENIED", problem.code);
    }

    // ─── 选中班级 selectedClass / currentClass：V(G)=2 ───

    @Test
    @DisplayName("当前班级 CC1：已选中 → 返回选中 ID")
    void currentClassReturnsSelected() {
        var request = new MockHttpServletRequest("GET", "/api/v1/recitations");
        request.setAttribute(ClassScope.class.getName() + ".scope", CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertEquals(Optional.of(CID), ClassScope.selectedClass());
            assertEquals(CID, ClassScope.currentClass());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @DisplayName("当前班级 CC2：未选中 → 400 MISSING_CLASS_ID")
    void currentClassRejectsMissingSelection() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
            new MockHttpServletRequest("GET", "/api/v1/recitations")));
        try {
            assertTrue(ClassScope.selectedClass().isEmpty());
            ApiProblem problem = assertThrows(ApiProblem.class, ClassScope::currentClass);
            assertEquals(400, problem.status);
            assertEquals("MISSING_CLASS_ID", problem.code);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    // ─── 拦截器 preHandle：班级选择器（切换）与失去资格清除选中态 ───

    @Test
    @DisplayName("选择器 I1：学生携带 X-Class-Id → 授权并写入选中作用域")
    void selectorSwitchesToSelectedClass() throws Exception {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", CID)));
        var request = new MockHttpServletRequest("GET", "/api/v1/recitations");
        request.addHeader(ClassScope.HEADER, CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertTrue(interceptor().preHandle(request, new MockHttpServletResponse(), new Object()));
            assertEquals(Optional.of(CID), ClassScope.selectedClass());
            assertEquals(CID, ClassScope.currentClass());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @DisplayName("选择器 I2：学生在多个班级间切换 → 选中态随 X-Class-Id 更新")
    void selectorSwitchesBetweenClasses() throws Exception {
        String other = "00000000-0000-0000-0000-000000000011";
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID))).thenReturn(Optional.of(Map.of("id", CID)));
        when(db.find(contains("JOIN class_membership"), eq(other), eq(UID))).thenReturn(Optional.of(Map.of("id", other)));

        for (String id : List.of(CID, other)) {
            var request = new MockHttpServletRequest("GET", "/api/v1/recitations");
            request.addHeader(ClassScope.HEADER, id);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            try {
                assertTrue(interceptor().preHandle(request, new MockHttpServletResponse(), new Object()));
                assertEquals(id, ClassScope.currentClass());
            } finally {
                RequestContextHolder.resetRequestAttributes();
            }
        }
    }

    @Test
    @DisplayName("选择器 I3：失去班级访问资格 → 403 且不写入选中态（清除缓存/选中）")
    void selectorClearsSelectionWhenAccessLost() throws Exception {
        when(db.find(contains("JOIN class_membership"), eq(CID), eq(UID))).thenReturn(Optional.empty());
        var request = new MockHttpServletRequest("GET", "/api/v1/recitations");
        request.addHeader(ClassScope.HEADER, CID);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            ApiProblem problem = assertThrows(ApiProblem.class,
                () -> interceptor().preHandle(request, new MockHttpServletResponse(), new Object()));
            assertEquals(403, problem.status);
            assertEquals("CLASS_ACCESS_DENIED", problem.code);
            // 拒绝后不写入 SCOPE → 选中态被清除，后续 currentClass 将要求重新选择
            assertTrue(ClassScope.selectedClass().isEmpty());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @DisplayName("选择器 I4：无 X-Class-Id 的 GET → 自动选中首个已加入班级")
    void selectorAutoSelectsFirstClass() throws Exception {
        when(db.find(contains("ORDER BY m.joined_at,c.id LIMIT 1"), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", CID)));
        var request = new MockHttpServletRequest("GET", "/api/v1/recitations");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertTrue(interceptor().preHandle(request, new MockHttpServletResponse(), new Object()));
            assertEquals(Optional.of(CID), ClassScope.selectedClass());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @DisplayName("选择器 I5：未认证请求 → 放行（由安全层处理）")
    void selectorPassesUnauthenticated() throws Exception {
        SecurityContextHolder.clearContext();
        var request = new MockHttpServletRequest("GET", "/api/v1/recitations");
        assertTrue(interceptor().preHandle(request, new MockHttpServletResponse(), new Object()));
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("选择器 I6：无 X-Class-Id 的写请求 → 放行（由控制器 currentClass 兜底）")
    void selectorPassesWriteWithoutHeader() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/recitations");
        assertTrue(interceptor().preHandle(request, new MockHttpServletResponse(), new Object()));
        assertTrue(ClassScope.selectedClass().isEmpty());
        verifyNoInteractions(db);
    }
}
