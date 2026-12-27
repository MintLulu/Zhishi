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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 管理端「班级管理」白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑测试目标「管理端班级与账号管理模块用于超级管理员创建和管理班级」与
 * 「教师和班级之间为多对多关系，一个教师可以管理多个班级，一个班级可以由多个教师共同管理」：
 * 班级的创建/改名/禁用/恢复/逻辑删除仅超管可执行，入班码重置按班级授权下放给教师，
 * 教师仅能调整所属启用班级中的学生，班级成员与教师-班级分配统一写入 {@code class_membership}。
 *
 * <p>每个「校验点」（会改变控制流的判定 / 会抛异常的校验调用）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}。
 *
 * <pre>
 * 方法                    V(G)  独立路径            测试用例
 * createClass()             5  C1..C5             createClass*
 * updateClass()             8  U1..U8             updateClass*
 * deleteClass()             3  D1..D3             deleteClass*
 * batchClassMembers()       9  B1..B9             batchMembers*
 * assignClasses()           5  A1..A5             assignClasses*
 * memberCandidates()        4  M1..M4             memberCandidates*
 * </pre>
 */
class AdminClassManagementTest {
    private static final String SUPER_ID = "00000000-0000-0000-0000-000000000009";
    private static final String TEACHER_ID = "00000000-0000-0000-0000-000000000020";
    private static final String STUDENT_ID = "00000000-0000-0000-0000-000000000030";
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";

    private final Store db = mock(Store.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final Admin admin = new Admin(db, scope, mock(Materials.class), mock(CredentialsIssuer.class));

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private void asSuper() { auth(SUPER_ID, "ADMIN"); }
    private void asTeacher() { auth(TEACHER_ID, "TEACHER"); }
    private void asStudent() { auth(STUDENT_ID, "STUDENT"); }

    /** 让班级行查询返回给定状态的班级。 */
    private void stubClass(String status) {
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "name", "计科1班", "status", status));
    }

    // ─── 创建班级 createClass()：V(G)=5（超管门禁 / 名称 / 自定义码 / 入班码冲突） ───

    @Test
    @DisplayName("创建班级 C1：超管未指定入班码 → 自动生成 8 位入班码并落审计")
    void createClassGeneratesJoinCode() {
        asSuper();

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.createClass(Map.of("name", "计科1班"));

        verify(db).run(startsWith("INSERT INTO school_class"), anyString(), eq("计科1班"),
            matches("[A-HJ-NP-Z2-9]{8}"));
        verify(db).run(contains("INSERT INTO audit"), eq(SUPER_ID), eq("CLASS_CREATE"),
            anyString(), eq("新增班级：计科1班"), any());
        assertEquals("计科1班", result.get("name"));
        assertNotNull(result.get("id"));
        assertTrue(result.get("joinCode").toString().matches("[A-HJ-NP-Z2-9]{8}"));
    }

    @Test
    @DisplayName("创建班级 C2：非超管（教师）→ 403 仅超级管理员可执行此操作")
    void createClassRequiresSuper() {
        asTeacher();

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.createClass(Map.of("name", "计科1班")));

        assertEquals(403, problem.status);
        assertEquals("仅超级管理员可执行此操作", problem.getMessage());
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("创建班级 C3：名称缺失/空白 → 400 校验失败")
    void createClassRequiresName() {
        asSuper();

        assertThrows(ApiProblem.class, () -> admin.createClass(Map.of()));
        assertThrows(ApiProblem.class, () -> admin.createClass(Map.of("name", "   ")));
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("创建班级 C4：自定义入班码 → 规范化大写去空白后写入")
    void createClassNormalizesCustomJoinCode() {
        asSuper();

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.createClass(
            Map.of("name", "计科1班", "joinCode", " hacker23 "));

        verify(db).run(startsWith("INSERT INTO school_class"), anyString(), eq("计科1班"), eq("HACKER23"));
        assertEquals("HACKER23", result.get("joinCode"));
    }

    @Test
    @DisplayName("创建班级 C5：入班码已被使用 → 409 冲突")
    void createClassRejectsDuplicateJoinCode() {
        asSuper();
        when(db.run(startsWith("INSERT INTO school_class"), any(), any(), any()))
            .thenThrow(new DataIntegrityViolationException("dup"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.createClass(Map.of("name", "计科1班", "joinCode", "TAKEN234")));

        assertEquals(409, problem.status);
        assertEquals("入班码已被使用，请换一个", problem.getMessage());
    }

    // ─── 更新班级 updateClass()：V(G)=8 ───

    @Test
    @DisplayName("更新班级 U1：教师纯重置入班码 → 按班级授权放行并签发新码")
    void updateClassTeacherResetsJoinCode() {
        asTeacher();
        stubClass("ACTIVE");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.updateClass(CLASS_ID, Map.of("resetJoinCode", true));

        verify(scope).require(CLASS_ID);
        assertNotNull(result.get("joinCode"));
        assertEquals(8, result.get("joinCode").toString().length());
    }

    @Test
    @DisplayName("更新班级 U2：教师改名/禁用/自定义码 → 403（仅超管可执行）")
    void updateClassTeacherCannotEditClass() {
        asTeacher();
        for (Map<String, Object> input : List.<Map<String, Object>>of(
                Map.of("name", "改名"),
                Map.of("status", "DISABLED"),
                Map.of("joinCode", "HACKER23"))) {
            ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.updateClass(CLASS_ID, input));
            assertEquals(403, problem.status);
        }
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("更新班级 U3：超管改名 → 写入新名称")
    void updateClassAdminRenames() {
        asSuper();
        stubClass("ACTIVE");

        admin.updateClass(CLASS_ID, Map.of("name", "新班级名"));

        verify(db).run("UPDATE school_class SET name=? WHERE id=?", "新班级名", CLASS_ID);
    }

    @Test
    @DisplayName("更新班级 U4：超管禁用班级 → 置 DISABLED")
    void updateClassAdminDisables() {
        asSuper();
        stubClass("ACTIVE");

        admin.updateClass(CLASS_ID, Map.of("status", "DISABLED"));

        verify(db).run("UPDATE school_class SET status=? WHERE id=?", "DISABLED", CLASS_ID);
    }

    @Test
    @DisplayName("更新班级 U5：超管恢复禁用班级 → 仅 status=ACTIVE 请求被放行")
    void updateClassAdminRestoresDisabledClass() {
        asSuper();
        stubClass("DISABLED");

        admin.updateClass(CLASS_ID, Map.of("status", "ACTIVE", "reason", "恢复"));

        verify(db).run("UPDATE school_class SET status=? WHERE id=?", "ACTIVE", CLASS_ID);
    }

    @Test
    @DisplayName("更新班级 U6：禁用班级上改名/改码 → 403 数据已冻结")
    void updateClassFreezesDisabledClassData() {
        asSuper();
        stubClass("DISABLED");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateClass(CLASS_ID, Map.of("name", "修改名")));

        assertEquals(403, problem.status);
        assertEquals("禁用班级的数据已冻结，请先恢复班级", problem.getMessage());
        verify(db, never()).run(contains("UPDATE school_class"), any(Object[].class));
    }

    @Test
    @DisplayName("更新班级 U7：自定义入班码重复 → 409 冲突")
    void updateClassRejectsDuplicateJoinCode() {
        asSuper();
        stubClass("ACTIVE");
        when(db.run(eq("UPDATE school_class SET class_code=? WHERE id=?"), anyString(), eq(CLASS_ID)))
            .thenThrow(new DataIntegrityViolationException("dup"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.updateClass(CLASS_ID, Map.of("joinCode", "taken234")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("更新班级 U8：无任何变更 → 返回仅 id 且不落审计")
    void updateClassNoChangeSkipsAudit() {
        asSuper();
        stubClass("ACTIVE");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.updateClass(CLASS_ID, Map.of());

        assertEquals(CLASS_ID, result.get("id"));
        assertFalse(result.containsKey("joinCode"));
        verify(db, never()).run(contains("INSERT INTO audit"), any(Object[].class));
    }

    // ─── 删除班级 deleteClass()：V(G)=3（超管门禁 / 冻结 / 逻辑删除） ───

    @Test
    @DisplayName("删除班级 D1：超管删除启用班级 → 逻辑删除并移出全部成员")
    void deleteClassLogicalDelete() {
        asSuper();
        stubClass("ACTIVE");

        admin.deleteClass(CLASS_ID, "结课归档");

        verify(db).run("UPDATE school_class SET status='DELETED',join_policy='CLOSED' WHERE id=?", CLASS_ID);
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE class_id=? AND state='ACTIVE'", CLASS_ID);
    }

    @Test
    @DisplayName("删除班级 D2：非超管 → 403")
    void deleteClassRequiresSuper() {
        asTeacher();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.deleteClass(CLASS_ID, ""));

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("删除班级 D3：禁用班级 → 403 数据已冻结")
    void deleteClassRejectsDisabled() {
        asSuper();
        stubClass("DISABLED");

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.deleteClass(CLASS_ID, ""));

        assertEquals(403, problem.status);
        assertEquals("禁用班级的数据已冻结，请先恢复班级", problem.getMessage());
    }

    // ─── 批量调整成员 batchClassMembers()：V(G)=9 ───

    @Test
    @DisplayName("成员调整 B1：学生角色 → 403")
    void batchMembersRejectsStudent() {
        asStudent();

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("成员调整 B2：教师无该班级管理权限 → 403")
    void batchMembersTeacherWithoutPermission() {
        asTeacher();
        stubClass("ACTIVE");
        when(db.find(contains("a.role='TEACHER'"), eq(CLASS_ID), eq(TEACHER_ID))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        assertEquals("没有该班级的管理权限", problem.getMessage());
    }

    @Test
    @DisplayName("成员调整 B3：教师调整教师/管理员关系 → 403 仅可调整学生")
    void batchMembersTeacherCannotAdjustTeacher() {
        asTeacher();
        stubClass("ACTIVE");
        when(db.find(contains("a.role='TEACHER'"), eq(CLASS_ID), eq(TEACHER_ID)))
            .thenReturn(Optional.of(Map.of("id", "teaching")));
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "TEACHER")));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        assertEquals("教师仅可调整学生成员", problem.getMessage());
    }

    @Test
    @DisplayName("成员调整 B4：超管添加新成员 → 写入 class_membership 并计数")
    void batchMembersAdminAddsMember() {
        asSuper();
        stubClass("ACTIVE");
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "STUDENT")));
        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Optional.empty());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.batchClassMembers(
            CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID)));

        assertEquals(1, result.get("affected"));
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), eq(STUDENT_ID));
    }

    @Test
    @DisplayName("成员调整 B5：禁用班级 → 403 冻结")
    void batchMembersRejectsDisabledClass() {
        asSuper();
        stubClass("DISABLED");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.batchClassMembers(CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID))));

        assertEquals(403, problem.status);
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("成员调整 B6：非法 action / 空成员列表 → 400")
    void batchMembersRejectsBadInput() {
        asSuper();
        stubClass("ACTIVE");

        assertEquals(400, assertThrows(ApiProblem.class, () -> admin.batchClassMembers(
            CLASS_ID, Map.of("action", "FOO", "userIds", List.of(STUDENT_ID)))).status);
        assertEquals(400, assertThrows(ApiProblem.class, () -> admin.batchClassMembers(
            CLASS_ID, Map.of("action", "ADD", "userIds", List.of()))).status);
    }

    @Test
    @DisplayName("成员调整 B7：非法 UUID / 重复 ID / 账号不存在 → 逐项失败不中断")
    void batchMembersReportsPerItemFailures() {
        asSuper();
        stubClass("ACTIVE");
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "STUDENT")));
        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Optional.empty());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.batchClassMembers(CLASS_ID,
            Map.of("action", "ADD", "userIds", List.of("not-a-uuid", STUDENT_ID, STUDENT_ID)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertEquals(1, result.get("affected"));
        assertEquals(Boolean.FALSE, items.get(0).get("success"));
        assertEquals(Boolean.TRUE, items.get(1).get("success"));
        assertEquals("成员 ID 重复", items.get(2).get("message"));
    }

    @Test
    @DisplayName("成员调整 B8：ADD 已是成员 / REMOVE 非成员 → 该项失败")
    void batchMembersRejectsExistingOrAbsentRelation() {
        asSuper();
        stubClass("ACTIVE");
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "STUDENT")));

        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", "member")));
        @SuppressWarnings("unchecked")
        Map<String, Object> add = (Map<String, Object>) admin.batchClassMembers(
            CLASS_ID, Map.of("action", "ADD", "userIds", List.of(STUDENT_ID)));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> addItems = (List<Map<String, Object>>) add.get("items");
        assertEquals(0, add.get("affected"));
        assertEquals("账号已是当前班级成员", addItems.get(0).get("message"));

        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Optional.empty());
        @SuppressWarnings("unchecked")
        Map<String, Object> remove = (Map<String, Object>) admin.batchClassMembers(
            CLASS_ID, Map.of("action", "REMOVE", "userIds", List.of(STUDENT_ID)));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> removeItems = (List<Map<String, Object>>) remove.get("items");
        assertEquals(0, remove.get("affected"));
        assertEquals("账号不是当前班级成员", removeItems.get(0).get("message"));
    }

    @Test
    @DisplayName("成员调整 B9：超管移出成员 → 置 REMOVED")
    void batchMembersAdminRemovesMember() {
        asSuper();
        stubClass("ACTIVE");
        when(db.find(contains("FROM app_user"), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", STUDENT_ID, "role", "STUDENT")));
        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(STUDENT_ID)))
            .thenReturn(Optional.of(Map.of("id", "member")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) admin.batchClassMembers(
            CLASS_ID, Map.of("action", "REMOVE", "userIds", List.of(STUDENT_ID)));

        assertEquals(1, result.get("affected"));
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE class_id=? AND user_id=? AND state='ACTIVE'",
            CLASS_ID, STUDENT_ID);
    }

    // ─── 教师-班级分配 assignClasses()：V(G)=5（多对多全量替换） ───

    @Test
    @DisplayName("班级分配 A1：超管为教师分配班级 → 全量替换其可管理班级")
    void assignClassesReplacesTeacherClasses() {
        asSuper();
        when(db.row(contains("role='TEACHER'"), eq(TEACHER_ID))).thenReturn(Map.of("id", TEACHER_ID));
        stubClass("ACTIVE");

        admin.assignClasses(TEACHER_ID, Map.of("classIds", List.of(CLASS_ID)));

        verify(db).run(contains("UPDATE class_membership SET state='REMOVED'"), eq(TEACHER_ID));
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), eq(TEACHER_ID));
        verify(db).run(contains("INSERT INTO audit"), eq(SUPER_ID), eq("ADMIN_CLASS_ASSIGN"),
            eq(TEACHER_ID), eq("设置可管理班级，共 1 个"));
    }

    @Test
    @DisplayName("班级分配 A2：非超管 → 403")
    void assignClassesRequiresSuper() {
        asTeacher();

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.assignClasses(TEACHER_ID, Map.of("classIds", List.of(CLASS_ID))));

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("班级分配 A3：classIds 非列表 → 400")
    void assignClassesRejectsMalformedClassIds() {
        asSuper();
        when(db.row(contains("role='TEACHER'"), eq(TEACHER_ID))).thenReturn(Map.of("id", TEACHER_ID));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.assignClasses(TEACHER_ID, Map.of("classIds", "not-a-list")));

        assertEquals(400, problem.status);
        assertEquals("请指定要分配的班级列表", problem.getMessage());
    }

    @Test
    @DisplayName("班级分配 A4：目标非教师 → 404")
    void assignClassesRejectsNonTeacher() {
        asSuper();
        when(db.row(contains("role='TEACHER'"), anyString()))
            .thenThrow(new ApiProblem(404, "RESOURCE_NOT_FOUND", "资源不存在"));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.assignClasses(TEACHER_ID, Map.of("classIds", List.of(CLASS_ID))));

        assertEquals(404, problem.status);
    }

    @Test
    @DisplayName("班级分配 A5：禁用班级新增成员 → 403 仅启用班级可新增")
    void assignClassesRejectsDisabledClass() {
        asSuper();
        when(db.row(contains("role='TEACHER'"), eq(TEACHER_ID))).thenReturn(Map.of("id", TEACHER_ID));
        stubClass("DISABLED");
        when(db.find(contains("FROM class_membership"), eq(CLASS_ID), eq(TEACHER_ID))).thenReturn(Optional.empty());

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.assignClasses(TEACHER_ID, Map.of("classIds", List.of(CLASS_ID))));

        assertEquals(403, problem.status);
        assertEquals("仅启用的班级可新增成员", problem.getMessage());
    }

    // ─── 候选成员 memberCandidates()：V(G)=4 ───

    @Test
    @DisplayName("候选成员 M1：学生角色 → 403")
    void memberCandidatesRejectsStudent() {
        asStudent();

        ApiProblem problem = assertThrows(ApiProblem.class, () -> admin.memberCandidates(CLASS_ID, "张"));

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("候选成员 M2：教师 → 候选仅限学生（不暴露教师/账号管理字段）")
    void memberCandidatesTeacherStudentsOnly() {
        asTeacher();
        when(db.list(anyString(), eq(CLASS_ID), eq("张"), eq("张"))).thenReturn(List.of());

        admin.memberCandidates(CLASS_ID, "张");

        verify(scope).require(CLASS_ID);
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CLASS_ID), eq("张"), eq("张"));
        assertTrue(sql.getValue().contains("a.role='STUDENT'"));
        assertFalse(sql.getValue().contains("a.role IN ('TEACHER','STUDENT')"));
    }

    @Test
    @DisplayName("候选成员 M3：超管 → 候选包含教师和学生")
    void memberCandidatesAdminBothRoles() {
        asSuper();
        when(db.list(anyString(), eq(CLASS_ID), eq("张"), eq("张"))).thenReturn(List.of());

        admin.memberCandidates(CLASS_ID, "张");

        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CLASS_ID), eq("张"), eq("张"));
        assertTrue(sql.getValue().contains("a.role IN ('TEACHER','STUDENT')"));
    }

    @Test
    @DisplayName("候选成员 M4：单个 ASCII 字符搜索词 → 不查询直接返回空")
    void memberCandidatesSkipsSingleAsciiChar() {
        asSuper();

        Object result = admin.memberCandidates(CLASS_ID, "a");

        assertEquals(List.of(), result);
        verify(db, never()).list(contains("FROM app_user"), any(Object[].class));
    }
}
