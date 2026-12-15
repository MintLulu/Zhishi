package cn.zhishi.admin;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ClassManagementBoundaryTest {
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final String UID = "00000000-0000-0000-0000-000000000020";
    private final Store db = mock(Store.class);
    private final ClassScope scope = new ClassScope(db);
    private final Admin admin = new Admin(db, scope, mock(Materials.class), mock(CredentialsIssuer.class));

    @BeforeEach void setup() { auth("ADMIN"); }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private void auth(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(UID, role, "ACTIVE", false), null, List.of()));
    }
    private void classroom(String status) {
        var row = Map.<String,Object>of("id", CID, "name", "测试班", "status", status);
        when(db.row(contains("FROM school_class"), eq(CID))).thenReturn(row);
        when(db.find(contains("FROM school_class"), anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("status='ACTIVE'") && !"ACTIVE".equals(status)
                || sql.contains("status<>'DELETED'") && "DELETED".equals(status)) return Optional.empty();
            return Optional.of(row);
        });
        when(db.find(contains("FROM school_class"), eq(CID), eq(UID))).thenReturn(
            "ACTIVE".equals(status) ? Optional.of(row) : Optional.empty());
    }

    @Test void disabledClassRejectsBatchAdditionBeforeWritingMembers() {
        classroom("DISABLED");
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "ADD", "userIds", List.of(UID))));
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }
    @Test void disabledClassRejectsRemovalWithoutChangingFrozenMembers() {
        classroom("DISABLED");
        when(db.find(contains("FROM app_user"), eq(UID))).thenReturn(Optional.of(Map.of("id", UID)));
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "REMOVE", "userIds", List.of(UID))));
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }
    @Test void disabledClassRejectsTeacherAssignmentBeforeReplacingMemberships() {
        classroom("DISABLED");
        when(db.row(contains("FROM app_user"), eq(UID))).thenReturn(Map.of("id", UID));
        assertThrows(ApiProblem.class, () -> admin.assignClasses(UID, Map.of("classIds", List.of(CID))));
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }
    @ParameterizedTest @ValueSource(strings={"STUDENT", "TEACHER"})
    void disabledClassRejectsExcelImportsWithoutCreatingAccounts(String role) {
        classroom("DISABLED");
        var tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        var imports = new AccountImport(db, mock(CredentialsIssuer.class), tx);
        var input = Map.<String,Object>of("rows", List.of(Map.of("account", "new-user", "displayName", "新用户", "classCodes", "CODE")));
        var result = "STUDENT".equals(role) ? imports.importStudents(input) : imports.importTeachers(input);
        assertEquals(0, result.get("succeeded"));
        verify(db, never()).run(contains("INSERT INTO app_user"), any(Object[].class));
    }
    @Test void adminCanReadDisabledMembersWithoutOpeningActiveScope() {
        classroom("DISABLED");
        assertDoesNotThrow(() -> admin.members(CID, "", "", ""));
        assertFalse(scope.permits(new CurrentUser(UID, "ADMIN", "ACTIVE", false), CID));
    }
    @ParameterizedTest @ValueSource(strings={"TEACHER", "STUDENT"})
    void nonAdminCannotReadDisabledMembers(String role) {
        classroom("DISABLED"); auth(role);
        assertThrows(ApiProblem.class, () -> admin.members(CID, "", "", ""));
    }
    @Test void adminCannotReadDeletedMembers() {
        classroom("DELETED");
        assertThrows(ApiProblem.class, () -> admin.members(CID, "", "", ""));
    }
    @Test void explicitClassManagementIgnoresSelectedHeaderButLearningRequiresActiveScope() throws Exception {
        classroom("DISABLED");
        var registry = new InterceptorRegistry();
        scope.addInterceptors(registry);
        @SuppressWarnings("unchecked") var interceptors = (List<HandlerInterceptor>) ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        var interceptor = interceptors.getFirst();
        var read = new MockHttpServletRequest("GET", "/api/v1/admin/classes/" + CID + "/members");
        read.addHeader(ClassScope.HEADER, CID);
        assertTrue(interceptor.preHandle(read, new MockHttpServletResponse(), new Object()));
        for (String method : List.of("GET", "POST", "PUT")) {
            var request = new MockHttpServletRequest(method, "/api/v1/recitations");
            request.addHeader(ClassScope.HEADER, CID);
            assertThrows(ApiProblem.class, () -> interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }
        var write = new MockHttpServletRequest("POST", "/api/v1/admin/classes/" + CID + "/members/batch");
        write.addHeader(ClassScope.HEADER, CID);
        assertTrue(interceptor.preHandle(write, new MockHttpServletResponse(), new Object()));
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "ADD", "userIds", List.of(UID))));
        for (String path : List.of("/api/v1/admin/users", "/api/v1/admin/classes/" + CID + "/ai/settings")) {
            var request = new MockHttpServletRequest("GET", path);
            request.addHeader(ClassScope.HEADER, CID);
            assertThrows(ApiProblem.class, () -> interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }
        var unsupported = new MockHttpServletRequest("PUT", "/api/v1/admin/classes/" + CID + "/materials");
        unsupported.addHeader(ClassScope.HEADER, CID);
        assertThrows(ApiProblem.class, () -> interceptor.preHandle(unsupported, new MockHttpServletResponse(), new Object()));
    }
    @Test void customCodeIsNormalizedAndDuplicatesRejected() {
        @SuppressWarnings("unchecked") var result = (Map<String,Object>)admin.createClass(Map.of("name", "测试班", "joinCode", " hacker23 "));
        assertEquals("HACKER23", result.get("joinCode"));
        when(db.run(contains("INSERT INTO school_class"), anyString(), anyString(), eq("TAKEN234")))
            .thenThrow(new DataIntegrityViolationException("duplicate"));
        assertEquals(409, assertThrows(ApiProblem.class, () -> admin.createClass(Map.of("name", "测试班", "joinCode", "taken234"))).status);
    }
    @Test void blankCodeGeneratesRandomCodeAndTeacherCannotCustomize() {
        @SuppressWarnings("unchecked") var result = (Map<String,Object>)admin.createClass(Map.of("name", "测试班", "joinCode", " "));
        assertTrue(result.get("joinCode").toString().matches("[A-HJ-NP-Z2-9]{8}"));
        auth("TEACHER");
        assertThrows(ApiProblem.class, () -> admin.createClass(Map.of("name", "测试班", "joinCode", "HACKER23")));
        assertThrows(ApiProblem.class, () -> admin.updateClass(CID, Map.of("joinCode", "HACKER23")));
    }
    @Test void adminCanCustomizeActiveClassCodeAndDuplicatesAreRejected() {
        classroom("ACTIVE");
        @SuppressWarnings("unchecked") var custom = (Map<String,Object>)admin.updateClass(CID, Map.of("joinCode", " hacker23 "));
        assertEquals("HACKER23", custom.get("joinCode"));
        when(db.run(contains("UPDATE school_class SET class_code"), eq("TAKEN234"), eq(CID)))
            .thenThrow(new DataIntegrityViolationException("duplicate"));
        assertEquals(409, assertThrows(ApiProblem.class, () -> admin.updateClass(CID, Map.of("joinCode", "taken234"))).status);
        @SuppressWarnings("unchecked") var random = (Map<String,Object>)admin.updateClass(CID, Map.of("resetJoinCode", true));
        assertTrue(random.get("joinCode").toString().matches("[A-HJ-NP-Z2-9]{8}"));
    }
    @Test void disabledClassCanOnlyBeRestoredWithoutChangingItsData() {
        classroom("DISABLED");
        for (Map<String,Object> input : List.<Map<String,Object>>of(Map.of("joinCode", "CHANGED2"), Map.of("resetJoinCode", true),
                Map.of("name", "修改名"), Map.of("status", "ACTIVE", "joinCode", "CHANGED2"))) {
            assertThrows(ApiProblem.class, () -> admin.updateClass(CID, input));
        }
        assertThrows(ApiProblem.class, () -> admin.deleteClass(CID, ""));
        verify(db, never()).run(anyString(), any(Object[].class));
        admin.updateClass(CID, Map.of("status", "ACTIVE", "reason", "恢复"));
        verify(db).run("UPDATE school_class SET status=? WHERE id=?", "ACTIVE", CID);
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }
    @Test void replacingEditableClassAssignmentsPreservesFrozenClassMemberships() {
        when(db.row(contains("FROM app_user"), eq(UID))).thenReturn(Map.of("id", UID));
        admin.assignClasses(UID, Map.of("classIds", List.of()));
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).run(sql.capture(), eq(UID));
        assertTrue(sql.getValue().contains("school_class"));
        assertTrue(sql.getValue().contains("status='ACTIVE'"), "全量替换只能移出启用班，保留禁用班冻结关系");
    }
    @Test void resubmittingExistingDisabledAssignmentPreservesItWithoutRejoining() {
        classroom("DISABLED");
        when(db.row(contains("FROM app_user"), eq(UID))).thenReturn(Map.of("id", UID));
        when(db.find(contains("FROM class_membership"), eq(CID), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", "frozen-membership")));
        assertDoesNotThrow(() -> admin.assignClasses(UID, Map.of("classIds", List.of(CID))));
        verify(db, never()).run(contains("INSERT INTO class_membership"), any(Object[].class));
    }
    @ParameterizedTest @ValueSource(strings={"ADD", "REMOVE"})
    void teacherCanAdjustStudentsInActiveManagedClass(String action) {
        classroom("ACTIVE"); auth("TEACHER");
        when(db.find(contains("FROM class_membership"), eq(CID), eq(UID))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("a.role='TEACHER'")) return Optional.of(Map.of("id", "teaching"));
            return "ADD".equals(action) ? Optional.empty() : Optional.of(Map.of("id", "member"));
        });
        when(db.find(contains("FROM app_user"), eq(UID))).thenReturn(Optional.of(Map.of("id", UID, "role", "STUDENT")));
        @SuppressWarnings("unchecked") var result = (Map<String,Object>)admin.batchClassMembers(CID, Map.of("action", action, "userIds", List.of(UID)));
        assertEquals(1, result.get("affected"));
    }
    @ParameterizedTest @ValueSource(strings={"TEACHER", "ADMIN"})
    void teacherCannotAdjustTeachingRelationships(String role) {
        classroom("ACTIVE"); auth("TEACHER");
        when(db.find(contains("FROM class_membership"), eq(CID), eq(UID))).thenReturn(Optional.of(Map.of("id", "teaching")));
        when(db.find(contains("FROM app_user"), eq(UID))).thenReturn(Optional.of(Map.of("id", UID, "role", role)));
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "REMOVE", "userIds", List.of(UID))));
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }
    @Test void teacherCannotAdjustDisabledOrUnmanagedClasses() {
        classroom("DISABLED"); auth("TEACHER");
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "REMOVE", "userIds", List.of(UID))));
        classroom("ACTIVE");
        when(db.find(contains("FROM school_class"), eq(CID), eq(UID))).thenReturn(Optional.empty());
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "ADD", "userIds", List.of(UID))));
    }
    @Test void teacherAuthorityIsCheckedWithCurrentReadAfterLockingClass() {
        classroom("ACTIVE"); auth("TEACHER");
        // 普通作用域读仍能看见原关系，但锁定后的当前读已看不到被撤销的任教权限。
        when(db.find(contains("FROM class_membership"), eq(CID), eq(UID))).thenReturn(Optional.empty());
        assertThrows(ApiProblem.class, () -> admin.batchClassMembers(CID, Map.of("action", "ADD", "userIds", List.of(UID))));
        var order = inOrder(db);
        order.verify(db).row(contains("FOR UPDATE"), eq(CID));
        order.verify(db).find(argThat(sql -> sql.contains("FROM class_membership") && sql.contains("FOR UPDATE")), eq(CID), eq(UID));
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }
    @Test void teacherCandidatesQueryIsStudentOnlyAndDoesNotExposeAccountManagementFields() {
        classroom("ACTIVE"); auth("TEACHER");
        admin.memberCandidates(CID, "张");
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(CID), eq("张"), eq("张"));
        assertTrue(sql.getValue().contains("a.role='STUDENT'"));
        assertTrue(sql.getValue().contains("AS isMember"));
        assertTrue(sql.getValue().contains("LIMIT 100"));
        assertTrue(sql.getValue().contains("NOT EXISTS"), "已入班成员必须在LIMIT前排除，避免占满候选名额");
        assertFalse(sql.getValue().contains("password"));
        assertFalse(sql.getValue().contains("created_at"));
    }
    @Test void disabledOrUnmanagedCandidateLookupIsRejected() {
        classroom("DISABLED");
        assertThrows(ApiProblem.class, () -> admin.memberCandidates(CID, ""));
        classroom("ACTIVE"); auth("TEACHER");
        when(db.find(contains("FROM school_class"), eq(CID), eq(UID))).thenReturn(Optional.empty());
        assertThrows(ApiProblem.class, () -> admin.memberCandidates(CID, ""));
        verify(db, never()).list(contains("FROM app_user"), any(Object[].class));
    }
    @ParameterizedTest @ValueSource(strings={"stats", "activity", "classroom", "assignments", "reports", "announcements", "settings", "posts", "posts/post-id"})
    void adminCanReadFrozenManagementSnapshotsButCannotWrite(String resource) throws Exception {
        classroom("DISABLED");
        var registry = new InterceptorRegistry();
        scope.addInterceptors(registry);
        @SuppressWarnings("unchecked") var interceptors = (List<HandlerInterceptor>) ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        var interceptor = interceptors.getFirst();
        String path = "/api/v1/admin/" + resource;
        var read = new MockHttpServletRequest("GET", path);
        read.addHeader(ClassScope.HEADER, CID);
        assertTrue(interceptor.preHandle(read, new MockHttpServletResponse(), new Object()));
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(read));
        try { assertEquals(CID, ClassScope.currentClass()); }
        finally { org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); }
        for (String method : List.of("POST", "PUT", "DELETE")) {
            var write = new MockHttpServletRequest(method, path);
            write.addHeader(ClassScope.HEADER, CID);
            assertThrows(ApiProblem.class, () -> interceptor.preHandle(write, new MockHttpServletResponse(), new Object()));
        }
        for (String role : List.of("TEACHER", "STUDENT")) {
            auth(role);
            assertThrows(ApiProblem.class, () -> interceptor.preHandle(read, new MockHttpServletResponse(), new Object()));
        }
        auth("ADMIN"); classroom("DELETED");
        assertThrows(ApiProblem.class, () -> interceptor.preHandle(read, new MockHttpServletResponse(), new Object()));
    }
}
