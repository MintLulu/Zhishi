package cn.zhishi.admin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.CurrentUser;
import cn.zhishi.account.Tokens;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Admin「创建教师/学生账号 + 停用账号」白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑测试目标「管理员创建的教师和学生账号首次登录时必须修改初始密码」与
 * 「被禁用的账号不能继续访问系统」：创建时写入 {@code must_change_password=TRUE} 并签发
 * 一次性初始口令摘要（{@code password_setup_digest}），停用时置 DISABLED 并立即吊销会话。
 */
class AdminAccountCreationTest {
    private static final String SUPER_ID = "00000000-0000-0000-0000-000000000009";
    private static final String STUDENT_ID = "00000000-0000-0000-0000-000000000030";

    private final Store db = mock(Store.class);
    private final CredentialsIssuer credentials = mock(CredentialsIssuer.class);
    private final Admin admin = new Admin(db, mock(ClassScope.class), mock(Materials.class), credentials);

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    // ─── 创建教师账号 createAdmin ───

    @Test
    @DisplayName("创建教师 T1：超管创建 → TEACHER/ACTIVE 且 must_change_password=TRUE，返回初始口令")
    void createAdminIssuesTeacherWithInitialPassword() {
        asSuper();
        stubIssued("InitToken1234");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.createAdmin(Map.of(
            "account", "teacher@example.com", "displayName", "王老师"));

        // 写入 TEACHER/ACTIVE、must_change_password=TRUE，并保存初始口令摘要
        verify(db).run(argThat(sql -> sql.startsWith("INSERT INTO app_user")
                && sql.contains("'TEACHER'") && sql.contains("'ACTIVE'") && sql.contains("TRUE")),
            anyString(), eq("teacher@example.com"), eq("王老师"), eq("hash"), eq(Tokens.sha256("InitToken1234")));
        assertEquals("InitToken1234", result.get("setupToken"));
        assertNotNull(result.get("id"));
    }

    @Test
    @DisplayName("创建教师 T2：非超管 → 403 FORBIDDEN")
    void createAdminRequiresSuper() {
        asRole("TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.createAdmin(Map.of("account", "teacher@example.com", "displayName", "王老师")));

        assertEquals(403, problem.status);
        assertEquals("FORBIDDEN", problem.code);
    }

    @Test
    @DisplayName("创建教师 T3：账号重复 → 409 CONFLICT")
    void createAdminRejectsDuplicateAccount() {
        asSuper();
        stubIssued("InitToken1234");
        when(db.run(startsWith("INSERT INTO app_user"), any(), any(), any(), any(), any()))
            .thenThrow(new DuplicateKeyException("dup"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.createAdmin(Map.of("account", "teacher@example.com", "displayName", "王老师")));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
    }

    // ─── 创建学生账号 createGlobalStudent ───

    @Test
    @DisplayName("创建学生 S1：超管创建 → STUDENT/ACTIVE 且 must_change_password=TRUE，返回初始口令")
    void createGlobalStudentIssuesStudentWithInitialPassword() {
        asSuper();
        stubIssued("InitToken5678");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.createGlobalStudent(Map.of(
            "account", "student@example.com", "displayName", "小明"));

        verify(db).run(argThat(sql -> sql.startsWith("INSERT INTO app_user")
                && sql.contains("'STUDENT'") && sql.contains("'ACTIVE'") && sql.contains("TRUE")),
            anyString(), eq("student@example.com"), eq("小明"), eq("hash"), eq(Tokens.sha256("InitToken5678")));
        assertEquals("InitToken5678", result.get("setupToken"));
    }

    // ─── 停用账号（支撑「被禁用的账号不能继续访问系统」） ───

    @Test
    @DisplayName("停用学生 D1：超管停用 → 置 DISABLED 并立即吊销其全部会话")
    void disableStudentRevokesSessions() {
        asSuper();
        when(db.row(eq("SELECT id,status FROM app_user WHERE id=? AND role='STUDENT' AND status<>'DELETED' FOR UPDATE"),
            eq(STUDENT_ID))).thenReturn(Map.of("status", "ACTIVE"));

        admin.updateGlobalStudent(STUDENT_ID, Map.of("enabled", false, "reason", "违规"));

        verify(db).run(eq("UPDATE app_user SET status=? WHERE id=?"), eq("DISABLED"), eq(STUDENT_ID));
        verify(db).run(eq("UPDATE auth_session SET revoked=TRUE WHERE user_id=?"), eq(STUDENT_ID));
    }

    // ─── helpers ───

    private void asSuper() { asRole("ADMIN"); }

    private void asRole(String role) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new CurrentUser(SUPER_ID, role, "ACTIVE", false), null, List.of()));
    }

    private void stubIssued(String setupToken) {
        when(credentials.issue()).thenReturn(
            new CredentialsIssuer.Issued(setupToken, "hash", Tokens.sha256(setupToken)));
    }
}
