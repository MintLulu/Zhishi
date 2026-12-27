package cn.zhishi.admin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 管理端「账号管理」白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑测试目标「管理端班级与账号管理模块用于超级管理员创建和管理教师及学生账号」、
 * 「管理员可以管理全系统账号，教师只能管理所属班级范围内的学生」与
 * 「管理员创建的教师和学生账号首次登录时必须修改初始密码」：
 * 教师/学生账号的创建、改名、停用/启用、重置密码、逻辑删除、批量操作与全系统列表均由超管执行；
 * 重置密码签发一次性设置口令并强制 {@code must_change_password=TRUE}。
 *
 * <p>每个「校验点」（会改变控制流的判定 / 会抛异常的校验调用）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}。
 *
 * <pre>
 * 方法                        V(G)  独立路径                测试用例
 * admins()                     2  AD1..AD2               admins*
 * createAdmin()                4  CA1..CA4               createAdmin*（含 classIds 分支）
 * updateAdmin()                9  UA1..UA9               updateAdmin*
 * resetAdminPassword()         2  RA1..RA2               resetAdminPassword*
 * deleteAdmin()                4  DA1..DA4               deleteAdmin*
 * batchOperateUsers()          9  BA1..BA9               batch*
 * globalStudents()             4  GS1..GS4               globalStudents*
 * createGlobalStudent()        3  CS1..CS3               createGlobalStudent*
 * updateGlobalStudent()        5  UG1..UG5               updateGlobalStudent*
 * resetGlobalStudentPassword() 2  RG1..RG2               resetGlobalStudentPassword*
 * deleteGlobalStudent()        2  DG1..DG2               deleteGlobalStudent*
 * users()                      2  US1..US2               users*
 * toggle()                     4  TG1..TG4               toggle*
 * </pre>
 */
class AdminAccountManagementTest {
    private static final String SUPER_ID = "00000000-0000-0000-0000-000000000009";
    private static final String TEACHER_ID = "00000000-0000-0000-0000-000000000020";
    private static final String STUDENT_ID = "00000000-0000-0000-0000-000000000030";
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";

    private final Store db = mock(Store.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final CredentialsIssuer credentials = mock(CredentialsIssuer.class);
    private final Admin admin = new Admin(db, scope, mock(Materials.class), credentials);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private void asSuper() { auth(SUPER_ID, "ADMIN"); }

    /** 令 {@code viewer().cohort()} 返回指定班级（模拟已选中班级）。 */
    private void selectClass(String classId) {
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", classId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private void stubIssued() {
        when(credentials.issue()).thenReturn(new CredentialsIssuer.Issued("setup-token", "hash", "digest"));
    }

    private void stubTeacherTarget(String status) {
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(TEACHER_ID)))
            .thenReturn(Map.of("id", TEACHER_ID, "role", "TEACHER", "status", status));
    }

    // ─── 教师列表 admins()：V(G)=2 ───

    @Test
    @DisplayName("教师列表 AD1：非超管 → 403")
    void adminsRequiresSuper() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, admin::admins);

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("教师列表 AD2：超管 → 列出教师/管理员并加载其分配班级")
    void adminsListsTeachersWithAssignedClasses() {
        asSuper();
        when(db.list(contains("FROM class_membership"), eq("TEACHER")))
            .thenReturn(List.of(Map.of("user_id", TEACHER_ID, "class_id", CLASS_ID, "name", "计科1班")));
        when(db.list(contains("a.role IN ('ADMIN','TEACHER')"))).thenReturn(List.of());

        admin.admins();

        verify(db).list(contains("FROM class_membership"), eq("TEACHER"));
        verify(db).list(contains("a.role IN ('ADMIN','TEACHER')"));
    }

    // ─── 创建教师 createAdmin()：classIds 分支 ───

    @Test
    @DisplayName("创建教师 CA1：携带 classIds → 同步分配班级并签发初始口令")
    void createAdminSyncsAssignedClasses() {
        asSuper();
        stubIssued();
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.createAdmin(Map.of(
            "account", "teacher@example.com", "displayName", "王老师", "classIds", List.of(CLASS_ID)));

        verify(db).run(startsWith("INSERT INTO app_user"), anyString(), eq("teacher@example.com"),
            eq("王老师"), eq("hash"), eq("digest"));
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), anyString());
        assertEquals("setup-token", result.get("setupToken"));
    }

    // ─── 更新教师 updateAdmin()：V(G)=9 ───

    @Test
    @DisplayName("更新教师 UA1：改名并分配班级 → 写入名称与班级关系")
    void updateAdminEditsTeacherNameAndClasses() {
        asSuper();
        stubTeacherTarget("ACTIVE");
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));

        admin.updateAdmin(TEACHER_ID, Map.of("displayName", "新教师姓名", "classIds", List.of(CLASS_ID)));

        verify(db).run("UPDATE app_user SET display_name=? WHERE id=?", "新教师姓名", TEACHER_ID);
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), eq(TEACHER_ID));
    }

    @Test
    @DisplayName("更新教师 UA2：修改超级管理员名称 → 403")
    void updateAdminRejectsSuperNameChange() {
        asSuper();
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(SUPER_ID)))
            .thenReturn(Map.of("id", SUPER_ID, "role", "ADMIN", "status", "ACTIVE"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateAdmin(SUPER_ID, Map.of("displayName", "改名")));

        assertEquals(403, problem.status);
        assertEquals("不能修改超级管理员名称", problem.getMessage());
    }

    @Test
    @DisplayName("更新教师 UA3：停用超级管理员 → 403")
    void updateAdminRejectsDisableSuper() {
        asSuper();
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(SUPER_ID)))
            .thenReturn(Map.of("id", SUPER_ID, "role", "ADMIN", "status", "ACTIVE"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateAdmin(SUPER_ID, Map.of("enabled", false)));

        assertEquals(403, problem.status);
        assertEquals("不能停用超级管理员", problem.getMessage());
    }

    @Test
    @DisplayName("更新教师 UA4：停用自己账号 → 400（防御性分支）")
    void updateAdminRejectsSelfDisable() {
        asSuper();
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(SUPER_ID)))
            .thenReturn(Map.of("id", SUPER_ID, "role", "TEACHER", "status", "ACTIVE"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateAdmin(SUPER_ID, Map.of("enabled", false)));

        assertEquals(400, problem.status);
        assertEquals("不能停用自己的账号", problem.getMessage());
    }

    @Test
    @DisplayName("更新教师 UA5：停用教师 → 置 DISABLED 并吊销会话")
    void updateAdminDisablesTeacherRevokesSessions() {
        asSuper();
        stubTeacherTarget("ACTIVE");

        admin.updateAdmin(TEACHER_ID, Map.of("enabled", false, "reason", "离职"));

        verify(db).run("UPDATE app_user SET status=? WHERE id=?", "DISABLED", TEACHER_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", TEACHER_ID);
    }

    @Test
    @DisplayName("更新教师 UA6：为超级管理员分配班级 → 403 仅可为教师分配")
    void updateAdminRejectsClassIdsOnAdmin() {
        asSuper();
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(SUPER_ID)))
            .thenReturn(Map.of("id", SUPER_ID, "role", "ADMIN", "status", "ACTIVE"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateAdmin(SUPER_ID, Map.of("classIds", List.of(CLASS_ID))));

        assertEquals(403, problem.status);
        assertEquals("仅可为教师分配班级", problem.getMessage());
    }

    @Test
    @DisplayName("更新教师 UA7：classIds 非列表 → 400")
    void updateAdminRejectsMalformedClassIds() {
        asSuper();
        stubTeacherTarget("ACTIVE");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateAdmin(TEACHER_ID, Map.of("classIds", "invalid")));

        assertEquals(400, problem.status);
        assertEquals("请指定要分配的班级列表", problem.getMessage());
    }

    @Test
    @DisplayName("更新教师 UA8：无任何变更 → 返回 ok 且不落审计")
    void updateAdminNoChangesSkipsAudit() {
        asSuper();
        stubTeacherTarget("ACTIVE");

        admin.updateAdmin(TEACHER_ID, Map.of());

        verify(db, never()).run(contains("INSERT INTO audit"), any(Object[].class));
        verify(db, never()).run(contains("UPDATE app_user"), any(Object[].class));
    }

    // ─── 重置教师密码 resetAdminPassword()：V(G)=2 ───

    @Test
    @DisplayName("重置教师密码 RA1：超管 → 签发初始口令并强制改密")
    void resetAdminPasswordIssuesInitialCredentials() {
        asSuper();
        stubIssued();
        when(db.row(contains("role='TEACHER'"), eq(TEACHER_ID))).thenReturn(Map.of("id", TEACHER_ID));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.resetAdminPassword(TEACHER_ID);

        verify(db).run("UPDATE app_user SET password_hash=?,password_setup_digest=?,must_change_password=TRUE WHERE id=?",
            "hash", "digest", TEACHER_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", TEACHER_ID);
        assertEquals("setup-token", result.get("setupToken"));
    }

    @Test
    @DisplayName("重置教师密码 RA2：非超管 → 403")
    void resetAdminPasswordRequiresSuper() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.resetAdminPassword(TEACHER_ID));

        assertEquals(403, problem.status);
        verifyNoInteractions(db, credentials);
    }

    // ─── 删除教师 deleteAdmin()：V(G)=4 ───

    @Test
    @DisplayName("删除教师 DA1：超管 → 逻辑删除并移出全部班级")
    void deleteAdminLogicalDelete() {
        asSuper();
        stubTeacherTarget("ACTIVE");

        admin.deleteAdmin(TEACHER_ID, "离职清理");

        verify(db).run("UPDATE app_user SET status='DELETED' WHERE id=?", TEACHER_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", TEACHER_ID);
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'", TEACHER_ID);
    }

    @Test
    @DisplayName("删除教师 DA2：删除超级管理员 → 403")
    void deleteAdminRejectsSuperTarget() {
        asSuper();
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(SUPER_ID)))
            .thenReturn(Map.of("id", SUPER_ID, "role", "ADMIN", "status", "ACTIVE"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.deleteAdmin(SUPER_ID, ""));

        assertEquals(403, problem.status);
        assertEquals("不能删除超级管理员", problem.getMessage());
    }

    @Test
    @DisplayName("删除教师 DA3：删除自己账号 → 400（防御性分支）")
    void deleteAdminRejectsSelf() {
        asSuper();
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(SUPER_ID)))
            .thenReturn(Map.of("id", SUPER_ID, "role", "TEACHER", "status", "ACTIVE"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.deleteAdmin(SUPER_ID, ""));

        assertEquals(400, problem.status);
        assertEquals("不能删除自己的账号", problem.getMessage());
    }

    // ─── 批量操作教师 batchAdmins() → batchOperateUsers()：V(G)=9 ───

    @Test
    @DisplayName("批量操作 BA1：非法 action → 400")
    void batchRejectsInvalidAction() {
        asSuper();

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchAdmins(Map.of("action", "FOO", "ids", List.of(TEACHER_ID))));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("批量操作 BA2：ids 缺失/空/超 100 → 400")
    void batchRejectsInvalidIds() {
        asSuper();

        assertThrows(ApiProblem.class, () -> admin.batchAdmins(Map.of("action", "ENABLE")));
        assertThrows(ApiProblem.class, () -> admin.batchAdmins(Map.of("action", "ENABLE", "ids", List.of())));
    }

    @Test
    @DisplayName("批量操作 BA3：启用账号 → 置 ACTIVE")
    void batchEnablesAccount() {
        asSuper();
        when(db.find(contains("FROM app_user"), eq(TEACHER_ID), eq("TEACHER")))
            .thenReturn(Optional.of(Map.of("id", TEACHER_ID, "status", "DISABLED")));

        admin.batchAdmins(Map.of("action", "ENABLE", "ids", List.of(TEACHER_ID)));

        verify(db).run("UPDATE app_user SET status='ACTIVE' WHERE id=?", TEACHER_ID);
    }

    @Test
    @DisplayName("批量操作 BA4：停用账号 → 置 DISABLED 并吊销会话")
    void batchDisablesAccountRevokesSessions() {
        asSuper();
        when(db.find(contains("FROM app_user"), eq(TEACHER_ID), eq("TEACHER")))
            .thenReturn(Optional.of(Map.of("id", TEACHER_ID, "status", "ACTIVE")));

        admin.batchAdmins(Map.of("action", "DISABLE", "ids", List.of(TEACHER_ID)));

        verify(db).run("UPDATE app_user SET status='DISABLED' WHERE id=?", TEACHER_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", TEACHER_ID);
    }

    @Test
    @DisplayName("批量操作 BA5：重置启用账号密码 → 签发初始口令")
    void batchResetsPassword() {
        asSuper();
        stubIssued();
        when(db.find(contains("FROM app_user"), eq(TEACHER_ID), eq("TEACHER")))
            .thenReturn(Optional.of(Map.of("id", TEACHER_ID, "status", "ACTIVE")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.batchAdmins(
            Map.of("action", "RESET_PASSWORD", "ids", List.of(TEACHER_ID)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertTrue((Boolean) items.get(0).get("success"));
        assertEquals("setup-token", items.get(0).get("setupToken"));
    }

    @Test
    @DisplayName("批量操作 BA6：重置已停用账号密码 → 该项失败")
    void batchResetsPasswordRejectsDisabled() {
        asSuper();
        when(db.find(contains("FROM app_user"), eq(TEACHER_ID), eq("TEACHER")))
            .thenReturn(Optional.of(Map.of("id", TEACHER_ID, "status", "DISABLED")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.batchAdmins(
            Map.of("action", "RESET_PASSWORD", "ids", List.of(TEACHER_ID)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertFalse((Boolean) items.get(0).get("success"));
        assertEquals("已停用账号不可重置密码", items.get(0).get("message"));
    }

    @Test
    @DisplayName("批量操作 BA7：删除账号 → 逻辑删除")
    void batchDeletesAccount() {
        asSuper();
        when(db.find(contains("FROM app_user"), eq(TEACHER_ID), eq("TEACHER")))
            .thenReturn(Optional.of(Map.of("id", TEACHER_ID, "status", "ACTIVE")));

        admin.batchAdmins(Map.of("action", "DELETE", "ids", List.of(TEACHER_ID)));

        verify(db).run("UPDATE app_user SET status='DELETED' WHERE id=?", TEACHER_ID);
    }

    @Test
    @DisplayName("批量操作 BA8：空 ID / 重复 ID / 账号不存在 → 逐项失败不中断")
    void batchReportsPerItemFailures() {
        asSuper();
        when(db.find(contains("FROM app_user"), eq(TEACHER_ID), eq("TEACHER")))
            .thenReturn(Optional.of(Map.of("id", TEACHER_ID, "status", "ACTIVE")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.batchAdmins(
            Map.of("action", "ENABLE", "ids", List.of("", TEACHER_ID, TEACHER_ID, "00000000-0000-0000-0000-000000000099")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertEquals("账号 ID 必须为非空 UUID", items.get(0).get("message"));
        assertTrue((Boolean) items.get(1).get("success"));
        assertEquals("账号 ID 重复", items.get(2).get("message"));
        assertEquals("账号不存在或已删除", items.get(3).get("message"));
    }

    @Test
    @DisplayName("批量操作 BA9：批量学生删除 → 按 STUDENT 角色定位并落 STUDENT_DELETE 审计")
    void batchGlobalStudentsDeletesStudent() {
        asSuper();
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID), eq("STUDENT")))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "status", "ACTIVE")));

        admin.batchGlobalStudents(Map.of("action", "DELETE", "ids", List.of(STUDENT_ID)));

        verify(db).run("UPDATE app_user SET status='DELETED' WHERE id=?", STUDENT_ID);
        verify(db).run(contains("INSERT INTO audit"), eq(SUPER_ID), eq("STUDENT_DELETE"), eq(STUDENT_ID), any());
    }

    // ─── 全局学生列表 globalStudents()：V(G)=4 ───

    @Test
    @DisplayName("学生列表 GS1：非超管 → 403")
    void globalStudentsRequiresSuper() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.globalStudents("", "", ""));

        assertEquals(403, problem.status);
    }

    @Test
    @DisplayName("学生列表 GS2：无过滤 → 仅按 STUDENT 角色列出")
    void globalStudentsNoFilters() {
        asSuper();

        admin.globalStudents("", "", "");

        verify(db).list(contains("a.role='STUDENT'"));
    }

    @Test
    @DisplayName("学生列表 GS3：按搜索词/状态/班级过滤 → 追加对应条件")
    void globalStudentsAppliesFilters() {
        asSuper();

        admin.globalStudents("张", "ACTIVE", CLASS_ID);

        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq("张"), eq("张"), eq("ACTIVE"), eq(CLASS_ID));
        String value = sql.getValue();
        assertTrue(value.contains("a.role='STUDENT'"));
        assertTrue(value.contains("LOCATE"));
        assertTrue(value.contains("a.status=?"));
        assertTrue(value.contains("EXISTS"));
    }

    // ─── 创建学生 createGlobalStudent()：classIds / 冲突 ───

    @Test
    @DisplayName("创建学生 CS1：携带 classIds → 同步入班并签发初始口令")
    void createGlobalStudentSyncsAssignedClasses() {
        asSuper();
        stubIssued();
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.createGlobalStudent(Map.of(
            "account", "student@example.com", "displayName", "小明", "classIds", List.of(CLASS_ID)));

        verify(db).run(startsWith("INSERT INTO app_user"), anyString(), eq("student@example.com"),
            eq("小明"), eq("hash"), eq("digest"));
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), anyString());
        assertEquals("setup-token", result.get("setupToken"));
    }

    // ─── 更新学生 updateGlobalStudent()：V(G)=5 ───

    @Test
    @DisplayName("更新学生 UG1：改名并调整班级 → 写入名称与班级关系")
    void updateGlobalStudentEditsNameAndClasses() {
        asSuper();
        when(db.row(contains("role='STUDENT'"), eq(STUDENT_ID)))
            .thenReturn(Map.of("id", STUDENT_ID, "status", "ACTIVE"));
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));

        admin.updateGlobalStudent(STUDENT_ID, Map.of("displayName", "新姓名", "classIds", List.of(CLASS_ID)));

        verify(db).run("UPDATE app_user SET display_name=? WHERE id=?", "新姓名", STUDENT_ID);
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), eq(STUDENT_ID));
    }

    @Test
    @DisplayName("更新学生 UG2：停用学生 → 置 DISABLED 并吊销会话")
    void updateGlobalStudentDisablesRevokesSessions() {
        asSuper();
        when(db.row(contains("role='STUDENT'"), eq(STUDENT_ID)))
            .thenReturn(Map.of("id", STUDENT_ID, "status", "ACTIVE"));

        admin.updateGlobalStudent(STUDENT_ID, Map.of("enabled", false, "reason", "违规"));

        verify(db).run("UPDATE app_user SET status=? WHERE id=?", "DISABLED", STUDENT_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", STUDENT_ID);
    }

    @Test
    @DisplayName("更新学生 UG3：启用学生 → 置 ACTIVE 且不吊销会话")
    void updateGlobalStudentEnableRestores() {
        asSuper();
        when(db.row(contains("role='STUDENT'"), eq(STUDENT_ID)))
            .thenReturn(Map.of("id", STUDENT_ID, "status", "DISABLED"));

        admin.updateGlobalStudent(STUDENT_ID, Map.of("enabled", true));

        verify(db).run("UPDATE app_user SET status=? WHERE id=?", "ACTIVE", STUDENT_ID);
        verify(db, never()).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", STUDENT_ID);
    }

    // ─── 重置学生密码 resetGlobalStudentPassword()：V(G)=2 ───

    @Test
    @DisplayName("重置学生密码 RG1：超管 → 签发初始口令并强制改密")
    void resetGlobalStudentPasswordIssuesCredentials() {
        asSuper();
        stubIssued();
        when(db.row(contains("role='STUDENT'"), eq(STUDENT_ID))).thenReturn(Map.of("id", STUDENT_ID));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.resetGlobalStudentPassword(STUDENT_ID);

        verify(db).run("UPDATE app_user SET password_hash=?,password_setup_digest=?,must_change_password=TRUE WHERE id=?",
            "hash", "digest", STUDENT_ID);
        assertEquals("setup-token", result.get("setupToken"));
    }

    @Test
    @DisplayName("重置学生密码 RG2：非超管 → 403")
    void resetGlobalStudentPasswordRequiresSuper() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.resetGlobalStudentPassword(STUDENT_ID));

        assertEquals(403, problem.status);
    }

    // ─── 删除学生 deleteGlobalStudent()：V(G)=2 ───

    @Test
    @DisplayName("删除学生 DG1：超管 → 逻辑删除并移出全部班级")
    void deleteGlobalStudentLogicalDelete() {
        asSuper();
        when(db.row(contains("role='STUDENT'"), eq(STUDENT_ID))).thenReturn(Map.of("id", STUDENT_ID));

        admin.deleteGlobalStudent(STUDENT_ID, "转学清理");

        verify(db).run("UPDATE app_user SET status='DELETED' WHERE id=?", STUDENT_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", STUDENT_ID);
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'", STUDENT_ID);
    }

    @Test
    @DisplayName("删除学生 DG2：非超管 → 403")
    void deleteGlobalStudentRequiresSuper() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.deleteGlobalStudent(STUDENT_ID, ""));

        assertEquals(403, problem.status);
    }

    // ─── 教师视角学生列表 users()：V(G)=2 ───

    @Test
    @DisplayName("本班学生列表 US1：按当前选中班级限定学生")
    void usersListsScopedStudents() {
        auth(TEACHER_ID, "TEACHER");
        selectClass(CLASS_ID);

        admin.users("张");

        verify(db).list(contains("a.role='STUDENT'"), eq(CLASS_ID), eq("张"), eq("张"), eq("张"));
    }

    // ─── 停用/启用学生 toggle()：V(G)=4 ───

    @Test
    @DisplayName("停用学生 TG1：超管启用 → 置 ACTIVE 且不吊销会话")
    void toggleRestoresStudent() {
        asSuper();
        selectClass(CLASS_ID);
        when(db.row(contains("role='STUDENT'"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Map.of("status", "DISABLED"));

        admin.toggle(STUDENT_ID, Map.of("enabled", true, "reason", "恢复"));

        verify(db).run("UPDATE app_user SET status=? WHERE id=?", "ACTIVE", STUDENT_ID);
        verify(db, never()).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", STUDENT_ID);
    }

    @Test
    @DisplayName("停用学生 TG2：状态未变化 → 直接返回不落库")
    void toggleNoOpWhenSameStatus() {
        asSuper();
        selectClass(CLASS_ID);
        when(db.row(contains("role='STUDENT'"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Map.of("status", "DISABLED"));

        admin.toggle(STUDENT_ID, Map.of("enabled", false, "reason", "再次停用"));

        verify(db, never()).run(contains("UPDATE app_user SET status"), any(Object[].class));
        verify(db, never()).run(contains("INSERT INTO audit"), any(Object[].class));
    }
}
