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
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 管理端权限模块 {@link Admin} 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑测试目标「管理端用于教师和超级管理员管理班级及相关学习数据」：
 * <ul>
 *   <li>超级管理员（ADMIN）可以管理所有班级，教师（TEACHER）只能管理自己所属的班级。</li>
 *   <li>管理端功能：数据概览、学习材料、掌握情况、学习圈子、举报管理、班级成员、班级信息。</li>
 *   <li>高级设置（班级管理、教师管理、学生管理、材料管理、操作审计）仅超级管理员可访问。</li>
 *   <li>管理人员不得因此获得学生私人复述正文、个人关键词与私人笔记的访问权限。</li>
 * </ul>
 *
 * <p>判定点集中在 {@code classes}/{@code requireSuper}/{@code toggle}/{@code resetPassword}/
 * {@code updateClass}/{@code batchClassMembers}/{@code memberCandidates}/{@code stats} 的角色分支与
 * 隐私边界。纯角色谓词 {@link cn.zhishi.account.PasswordResetAuth} 已由
 * {@code account/PasswordResetAuthTest} 覆盖，此处通过真实端点行为验证其接线。
 *
 * <pre>
 * 权限判定点                       V(G)  独立路径                测试用例
 * classes() 班级列表                3  C1..C3                  classes*
 * requireSuper() 高级设置门禁        2  S1..S2                  superGate*
 * toggle() 停用学生                 3  T1..T3                  toggle*
 * resetPassword() 重置学生密码       3  R1..R3                  resetStudentPassword*
 * updateClass() 班级信息写入         3  U1..U3                  updateClass*
 * batchClassMembers() 成员调整       4  B1..B4                  batchMembers*
 * memberCandidates() 候选成员        3  M1..M3                  memberCandidates*
 * stats() 数据概览                  2  ST1..ST2                stats*
 * 隐私边界（不泄露私人数据）          2  P1..P2                  privacy*
 * </pre>
 */
class AdminPermissionTest {
    private static final String ADMIN_ID = "00000000-0000-0000-0000-000000000009";
    private static final String TEACHER_ID = "00000000-0000-0000-0000-000000000020";
    private static final String STUDENT_ID = "00000000-0000-0000-0000-000000000030";
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";
    private static final String VERSION_ID = "00000000-0000-0000-0000-000000000040";

    private final Store db = mock(Store.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final Materials materials = mock(Materials.class);
    private final CredentialsIssuer credentials = mock(CredentialsIssuer.class);
    private final Admin admin = new Admin(db, scope, materials, credentials);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    /** 令 {@code viewer().cohort()} 返回指定班级（模拟已选中班级）。 */
    private void selectClass(String classId) {
        var request = new MockHttpServletRequest();
        request.setAttribute(ClassScope.class.getName() + ".scope", classId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private void stubIssued() {
        when(credentials.issue()).thenReturn(new CredentialsIssuer.Issued("setup-token", "hash", "digest"));
    }

    // ─── 班级列表 classes()：V(G)=3（管理员 / 教师 / 其它角色） ───

    @Test
    @DisplayName("班级列表 C1：超级管理员 → 列出全部未删除班级（不按成员关系过滤）")
    void classesListsAllForAdmin() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString())).thenReturn(List.of());

        admin.classes();

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture());
        assertTrue(sql.getValue().contains("FROM school_class"));
        assertTrue(sql.getValue().contains("status<>'DELETED'"), "超管应看到全部未逻辑删除的班级");
        assertFalse(sql.getValue().contains("class_membership"), "超管列表不应被成员关系过滤");
    }

    @Test
    @DisplayName("班级列表 C2：教师 → 仅列出自己所属且启用的班级（成员关系过滤）")
    void classesListsOwnClassesForTeacher() {
        auth(TEACHER_ID, "TEACHER");
        when(db.list(anyString(), eq(TEACHER_ID))).thenReturn(List.of());

        admin.classes();

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(TEACHER_ID));
        assertTrue(sql.getValue().contains("JOIN class_membership"), "教师列表必须按成员关系过滤");
        assertTrue(sql.getValue().contains("m.user_id=?"));
        assertTrue(sql.getValue().contains("c.status='ACTIVE'"), "教师只能看到启用班级");
    }

    @Test
    @DisplayName("班级列表 C3：其它角色（学生）→ 仅列出其任教教师相关的启用班级")
    void classesFallsBackForNonAdminTeacher() {
        auth(STUDENT_ID, "STUDENT");
        when(db.list(anyString(), eq(STUDENT_ID))).thenReturn(List.of());

        admin.classes();

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(STUDENT_ID));
        assertTrue(sql.getValue().contains("EXISTS"), "回退路径按任教教师存在性过滤");
        assertTrue(sql.getValue().contains("teacher.role='TEACHER'"));
    }

    // ─── 高级设置门禁 requireSuper()：V(G)=2（管理员 / 非管理员） ───

    @Test
    @DisplayName("高级设置 S1：超级管理员可访问班级管理全量列表")
    void superGateAllowsAdmin() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString())).thenReturn(List.of());

        admin.allClasses();

        verify(db).list(contains("FROM school_class"));
    }

    @Test
    @DisplayName("高级设置 S2：教师访问高级设置 → 403 仅超级管理员可执行此操作")
    void superGateRejectsTeacher() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class, admin::allClasses);

        assertEquals(403, problem.status);
        assertEquals("FORBIDDEN", problem.code);
        assertEquals("仅超级管理员可执行此操作", problem.getMessage());
        verifyNoInteractions(db);
    }

    // ─── 停用学生 toggle()：V(G)=3（非超管 / 缺状态 / 超管停用） ───

    @Test
    @DisplayName("停用学生 T1：教师/学生角色 → 403 无权停用该学生账号")
    void toggleRejectsNonAdmin() {
        for (String role : List.of("TEACHER", "STUDENT")) {
            auth("TEACHER".equals(role) ? TEACHER_ID : STUDENT_ID, role);
            ApiProblem problem = assertThrows(ApiProblem.class,
                () -> admin.toggle(STUDENT_ID, Map.of("enabled", false, "reason", "违规")));
            assertEquals(403, problem.status);
            assertEquals("无权停用该学生账号", problem.getMessage());
        }
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("停用学生 T2：超级管理员未指定账号状态 → 400 请指定账号状态")
    void toggleRequiresEnabledFlag() {
        auth(ADMIN_ID, "ADMIN");
        selectClass(CLASS_ID);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.toggle(STUDENT_ID, Map.of()));

        assertEquals(400, problem.status);
        assertEquals("请指定账号状态", problem.getMessage());
    }

    @Test
    @DisplayName("停用学生 T3：超级管理员停用 → 置 DISABLED 并吊销其会话")
    void toggleDisablesStudent() {
        auth(ADMIN_ID, "ADMIN");
        selectClass(CLASS_ID);
        when(db.row(contains("role='STUDENT'"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Map.of("status", "ACTIVE"));

        admin.toggle(STUDENT_ID, Map.of("enabled", false, "reason", "违规"));

        verify(db).run("UPDATE app_user SET status=? WHERE id=?", "DISABLED", STUDENT_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", STUDENT_ID);
    }

    // ─── 重置学生密码 resetPassword()：V(G)=3（无权限 / 超管任意 / 教师本班） ───

    @Test
    @DisplayName("重置学生密码 R1：学生角色 → 403 无权重置该学生密码")
    void resetStudentPasswordRejectsStudent() {
        auth(STUDENT_ID, "STUDENT");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.resetPassword(STUDENT_ID));

        assertEquals(403, problem.status);
        assertEquals("无权重置该学生密码", problem.getMessage());
        verifyNoInteractions(db, credentials);
    }

    @Test
    @DisplayName("重置学生密码 R2：超级管理员 → 全局按学生身份定位（不受班级作用域约束）")
    void resetStudentPasswordForAdminAnyAccount() {
        auth(ADMIN_ID, "ADMIN");
        selectClass(CLASS_ID);
        stubIssued();
        when(db.row(contains("FROM app_user WHERE id=?"), eq(STUDENT_ID))).thenReturn(Map.of("id", STUDENT_ID));

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) admin.resetPassword(STUDENT_ID);

        assertEquals(STUDENT_ID, result.get("id"));
        assertEquals("setup-token", result.get("setupToken"));
        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).row(sql.capture(), eq(STUDENT_ID));
        assertTrue(sql.getValue().contains("FROM app_user WHERE id=?"));
        assertFalse(sql.getValue().contains("class_membership"), "超管重置密码不应受班级成员关系约束");
    }

    @Test
    @DisplayName("重置学生密码 R3：教师 → 只能重置自己所属班级的学生（班级作用域约束）")
    void resetStudentPasswordForTeacherScopedToClass() {
        auth(TEACHER_ID, "TEACHER");
        selectClass(CLASS_ID);
        stubIssued();
        when(db.row(contains("role='STUDENT'"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Map.of("id", STUDENT_ID));

        admin.resetPassword(STUDENT_ID);

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).row(sql.capture(), eq(CLASS_ID), eq(STUDENT_ID));
        assertTrue(sql.getValue().contains("class_membership"), "教师重置密码必须限定本班成员");
        assertTrue(sql.getValue().contains("m.class_id=?"));
        verify(db).run(contains("INSERT INTO audit"), eq(TEACHER_ID), eq("USER_PASSWORD_RESET"),
            eq(STUDENT_ID), eq("已签发初始登录口令"), eq(CLASS_ID));
    }

    // ─── 班级信息写入 updateClass()：V(G)=3（教师重置码 / 教师改名 / 超管改写） ───

    @Test
    @DisplayName("班级信息写入 U1：教师重置入班码 → 按班级授权放行（仅自己管理的班级）")
    void updateClassTeacherResetsJoinCode() {
        auth(TEACHER_ID, "TEACHER");
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "name", "计科1班", "status", "ACTIVE"));

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) admin.updateClass(CLASS_ID, Map.of("resetJoinCode", true));

        verify(scope).require(CLASS_ID);
        assertNotNull(result.get("joinCode"));
        assertEquals(8, result.get("joinCode").toString().length());
    }

    @Test
    @DisplayName("班级信息写入 U2：教师改名/禁用/自定义入班码 → 403（仅超管）")
    void updateClassTeacherCannotRenameOrCustomize() {
        auth(TEACHER_ID, "TEACHER");
        for (Map<String, Object> input : List.<Map<String, Object>>of(
                Map.of("name", "非法改名"),
                Map.of("joinCode", "HACKER23"),
                Map.of("status", "DISABLED"))) {
            ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.updateClass(CLASS_ID, input));
            assertEquals(403, problem.status);
            assertEquals("仅超级管理员可执行此操作", problem.getMessage());
        }
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("班级信息写入 U3：超级管理员可改名/禁用/自定义入班码")
    void updateClassAdminCanEdit() {
        auth(ADMIN_ID, "ADMIN");
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "name", "旧名", "status", "ACTIVE"));

        admin.updateClass(CLASS_ID, Map.of("name", "新名"));

        verify(db).run("UPDATE school_class SET name=? WHERE id=?", "新名", CLASS_ID);
    }

    // ─── 成员调整 batchClassMembers()：V(G)=4 ───

    @Test
    @DisplayName("成员调整 B1：学生角色 → 403 仅超级管理员可执行此操作")
    void batchMembersRejectsStudent() {
        auth(STUDENT_ID, "STUDENT");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        assertEquals("仅超级管理员可执行此操作", problem.getMessage());
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("成员调整 B2：教师无该班级管理权限 → 403 没有该班级的管理权限")
    void batchMembersTeacherWithoutPermission() {
        auth(TEACHER_ID, "TEACHER");
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));
        when(db.find(contains("a.role='TEACHER'"), eq(CLASS_ID), eq(TEACHER_ID))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        assertEquals("没有该班级的管理权限", problem.getMessage());
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("成员调整 B3：教师尝试调整教师/管理员关系 → 403 教师仅可调整学生成员")
    void batchMembersTeacherCannotAdjustTeacher() {
        auth(TEACHER_ID, "TEACHER");
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));
        when(db.find(contains("a.role='TEACHER'"), eq(CLASS_ID), eq(TEACHER_ID)))
            .thenReturn(Optional.of(Map.of("id", "teaching")));
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "TEACHER")));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        assertEquals("教师仅可调整学生成员", problem.getMessage());
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("成员调整 B4：超级管理员可调整师生关系")
    void batchMembersAdminAllowed() {
        auth(ADMIN_ID, "ADMIN");
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "STUDENT")));
        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Optional.empty());

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) admin.batchClassMembers(
            CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID)));

        assertEquals(1, result.get("affected"));
    }

    // ─── 候选成员 memberCandidates()：V(G)=3 ───

    @Test
    @DisplayName("候选成员 M1：学生角色 → 403（非超管也非教师）")
    void memberCandidatesRejectsStudent() {
        auth(STUDENT_ID, "STUDENT");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.memberCandidates(CLASS_ID, "张"));

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("候选成员 M2：教师 → 候选仅限学生（不暴露教师/账号管理字段）")
    void memberCandidatesTeacherStudentsOnly() {
        auth(TEACHER_ID, "TEACHER");
        when(db.list(anyString(), eq(CLASS_ID), eq("张"), eq("张"))).thenReturn(List.of());

        admin.memberCandidates(CLASS_ID, "张");

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CLASS_ID), eq("张"), eq("张"));
        assertTrue(sql.getValue().contains("a.role='STUDENT'"), "教师候选只能搜索学生");
        assertFalse(sql.getValue().contains("a.role IN ('TEACHER','STUDENT')"));
    }

    @Test
    @DisplayName("候选成员 M3：超级管理员 → 候选包含教师和学生")
    void memberCandidatesAdminBothRoles() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), eq(CLASS_ID), eq("张"), eq("张"))).thenReturn(List.of());

        admin.memberCandidates(CLASS_ID, "张");

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CLASS_ID), eq("张"), eq("张"));
        assertTrue(sql.getValue().contains("a.role IN ('TEACHER','STUDENT')"));
    }

    // ─── 数据概览 stats()：V(G)=2（超管全量 / 教师本班） ───

    @Test
    @DisplayName("数据概览 ST1：超级管理员 → 统计全部启用班级数量")
    void statsCountsAllClassesForAdmin() {
        auth(ADMIN_ID, "ADMIN");
        selectClass(CLASS_ID);

        admin.stats();

        verify(db).count(contains("FROM school_class WHERE status='ACTIVE'"));
    }

    @Test
    @DisplayName("数据概览 ST2：教师 → 仅统计自己所属启用班级数量")
    void statsCountsOwnClassesForTeacher() {
        auth(TEACHER_ID, "TEACHER");
        selectClass(CLASS_ID);

        admin.stats();

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).count(sql.capture(), eq(TEACHER_ID));
        assertTrue(sql.getValue().contains("JOIN class_membership"));
        assertTrue(sql.getValue().contains("m.user_id=?"));
    }

    // ─── 隐私边界：管理人员不得获得复述正文/个人关键词/私人笔记 ───

    @Test
    @DisplayName("隐私边界 P1：掌握情况明细仅返回自评等级，不暴露复述正文/关键词/笔记")
    void progressDetailsExcludesPrivateStudentData() {
        auth(ADMIN_ID, "ADMIN");
        when(db.row(contains("FROM material_version"), eq(VERSION_ID), eq(CLASS_ID)))
            .thenReturn(Map.of("id", VERSION_ID));
        when(db.list(contains("FROM knowledge_point"), eq(VERSION_ID))).thenReturn(List.of());
        when(db.list(contains("a.role='STUDENT'"), eq(CLASS_ID))).thenReturn(List.of());
        when(db.list(contains("FROM recent rc JOIN self_assessment"), eq(CLASS_ID), eq(VERSION_ID)))
            .thenReturn(List.of());

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) admin.progressDetails(CLASS_ID, VERSION_ID);

        assertTrue(result.containsKey("points"));
        assertTrue(result.containsKey("students"));
        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CLASS_ID), eq(VERSION_ID));
        String assessmentSql = sql.getValue();
        assertFalse(assessmentSql.contains("r.body"), "不得读取复述正文");
        assertFalse(assessmentSql.contains("supplement_body"), "不得读取复述草稿");
        assertFalse(assessmentSql.contains("student_keyword"), "不得读取个人关键词");
        assertFalse(assessmentSql.toLowerCase().contains("note"), "不得读取私人笔记");
    }

    @Test
    @DisplayName("隐私边界 P2：班级成员/候选查询不暴露密码、关键词、笔记等私人字段")
    void membersQueryExcludesPrivateFields() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), eq(CLASS_ID))).thenReturn(List.of());

        admin.members(CLASS_ID, "", "", "");

        verify(scope).requireReadable(CLASS_ID);
        var sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CLASS_ID));
        String membersSql = sql.getValue();
        assertFalse(membersSql.contains("password"), "不得暴露密码字段");
        assertFalse(membersSql.contains("student_keyword"), "不得暴露个人关键词");
        assertFalse(membersSql.toLowerCase().contains("note"), "不得暴露私人笔记");
        assertFalse(membersSql.contains("r.body"), "不得暴露复述正文");
    }
}
