package cn.zhishi.admin;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.learning.Materials;
import cn.zhishi.workspace.Classroom;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AdminRefactorTest {
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";
    private static final String TEACHER_ID = "00000000-0000-0000-0000-000000000020";
    private static final String STUDENT_ID = "00000000-0000-0000-0000-000000000030";
    private static final String VERSION_ID = "00000000-0000-0000-0000-000000000040";
    private static final String POINT_ID = "00000000-0000-0000-0000-000000000050";

    private final Store db = mock(Store.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final Materials materials = mock(Materials.class);
    private final CredentialsIssuer credentials = mock(CredentialsIssuer.class);
    private final Admin admin = new Admin(db, scope, materials, credentials);
    private final Classroom classroom = new Classroom(db);

    @BeforeEach
    void asAdmin() {
        auth("admin-1", "ADMIN");
        when(credentials.issue()).thenReturn(new CredentialsIssuer.Issued("setup-token", "hash", "digest"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    @Test
    void teacherClassesAndAssignmentsUseClassMembershipAsSingleSource() {
        when(db.row(contains("role='TEACHER'"), eq(TEACHER_ID))).thenReturn(Map.of("id", TEACHER_ID));
        when(db.row(contains("FROM school_class"), eq(CLASS_ID))).thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));

        admin.assignClasses(TEACHER_ID, Map.of("classIds", List.of(CLASS_ID)));

        verify(db).run(contains("UPDATE class_membership SET state='REMOVED'"), eq(TEACHER_ID));
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), eq(TEACHER_ID));
        verify(db, never()).run(contains("admin_class"), any(Object[].class));

        auth(TEACHER_ID, "TEACHER");
        when(db.list(anyString(), eq(TEACHER_ID))).thenReturn(List.of(Map.of("id", CLASS_ID, "name", "计科1班", "joinCode", "ABCD1234")));
        admin.classes();
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(TEACHER_ID));
        assertTrue(sql.getValue().contains("class_membership"));
        assertFalse(sql.getValue().contains("admin_class"));
    }

    @Test
    void teacherCanResetJoinCodeButCannotRenameClassViaEitherEndpoint() {
        auth(TEACHER_ID, "TEACHER");
        var renameLegacy = assertThrows(ApiProblem.class, () -> classroom.rename(Map.of("name", "非法改名")));
        assertEquals(403, renameLegacy.status);

        var renameNew = assertThrows(ApiProblem.class, () -> admin.updateClass(CLASS_ID, Map.of("name", "非法改名")));
        assertEquals(403, renameNew.status);

        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "name", "计科1班", "status", "ACTIVE"));
        @SuppressWarnings("unchecked")
        var reset = (Map<String, Object>) admin.updateClass(CLASS_ID, Map.of("resetJoinCode", true));
        verify(scope).require(CLASS_ID);
        assertNotNull(reset.get("joinCode"));
        assertEquals(8, reset.get("joinCode").toString().length());
    }

    @Test
    void logicalDeleteRevokesSessionsAndRemovesMemberships() {
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(TEACHER_ID)))
            .thenReturn(Map.of("id", TEACHER_ID, "role", "TEACHER", "status", "ACTIVE"));
        admin.deleteAdmin(TEACHER_ID, "离职清理");
        verify(db).run("UPDATE app_user SET status='DELETED' WHERE id=?", TEACHER_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", TEACHER_ID);
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'", TEACHER_ID);

        when(db.row(contains("role='STUDENT'"), eq(STUDENT_ID)))
            .thenReturn(Map.of("id", STUDENT_ID));
        admin.deleteGlobalStudent(STUDENT_ID, "转学清理");
        verify(db).run("UPDATE app_user SET status='DELETED' WHERE id=?", STUDENT_ID);
        verify(db).run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?", STUDENT_ID);
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE user_id=? AND state='ACTIVE'", STUDENT_ID);

        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "name", "旧班级", "status", "ACTIVE"));
        admin.deleteClass(CLASS_ID, "结课归档");
        verify(db).run("UPDATE school_class SET status='DELETED',join_policy='CLOSED' WHERE id=?", CLASS_ID);
        verify(db).run("UPDATE class_membership SET state='REMOVED' WHERE class_id=? AND state='ACTIVE'", CLASS_ID);
    }

    @Test
    void progressDetailsReturnsRatingsOnlyWithoutRecitationBody() {
        when(db.row(contains("FROM material_version"), eq(VERSION_ID), eq(CLASS_ID)))
            .thenReturn(Map.of("id", VERSION_ID));
        when(db.list(contains("FROM knowledge_point"), eq(VERSION_ID)))
            .thenReturn(List.of(Map.of("knowledgePointId", POINT_ID, "pointText", "TCP 三次握手", "positionNo", 1)));
        when(db.list(contains("a.role='STUDENT'"), eq(CLASS_ID)))
            .thenReturn(List.of(Map.of("studentId", STUDENT_ID, "account", "stu01", "displayName", "张三")));
        when(db.list(contains("FROM recent rc JOIN self_assessment"), eq(CLASS_ID), eq(VERSION_ID)))
            .thenReturn(List.of(Map.of("studentId", STUDENT_ID, "knowledgePointId", POINT_ID, "rating", "MASTERED")));

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) admin.progressDetails(CLASS_ID, VERSION_ID);
        @SuppressWarnings("unchecked")
        var students = (List<Map<String, Object>>) result.get("students");
        assertEquals(1, students.size());
        assertEquals(1, students.getFirst().get("mastered"));
        assertEquals(Map.of(POINT_ID, "MASTERED"), students.getFirst().get("ratings"));
        assertFalse(students.getFirst().containsKey("body"));
        verify(db).list(argThat((String sql) -> sql.contains("FROM recent rc JOIN self_assessment")
            && !sql.contains("r.body") && !sql.contains("supplement_body") && !sql.contains(" AS text")),
            eq(CLASS_ID), eq(VERSION_ID));
    }

    @Test
    void teacherEditSavesNameAndClassesTogether() {
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(TEACHER_ID)))
            .thenReturn(Map.of("id", TEACHER_ID, "role", "TEACHER", "status", "ACTIVE"));
        when(db.row(contains("FROM school_class"), eq(CLASS_ID)))
            .thenReturn(Map.of("id", CLASS_ID, "status", "ACTIVE"));

        admin.updateAdmin(TEACHER_ID, Map.of("displayName", "新教师姓名", "classIds", List.of(CLASS_ID)));

        verify(db).run("UPDATE app_user SET display_name=? WHERE id=?", "新教师姓名", TEACHER_ID);
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), eq(TEACHER_ID));
        assertNotNull(assertDoesNotThrow(() -> Admin.class.getMethod("updateAdmin", String.class, Map.class))
            .getAnnotation(org.springframework.transaction.annotation.Transactional.class));
    }

    @Test
    void teacherEditRejectsMalformedClassListAndSuperadminAssignments() {
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq(TEACHER_ID)))
            .thenReturn(Map.of("id", TEACHER_ID, "role", "TEACHER", "status", "ACTIVE"));
        assertEquals(400, assertThrows(ApiProblem.class,
            () -> admin.updateAdmin(TEACHER_ID, Map.of("classIds", "invalid"))).status);
        when(db.row(contains("role IN ('ADMIN','TEACHER')"), eq("admin-2")))
            .thenReturn(Map.of("id", "admin-2", "role", "ADMIN", "status", "ACTIVE"));
        assertEquals(403, assertThrows(ApiProblem.class,
            () -> admin.updateAdmin("admin-2", Map.of("classIds", List.of(CLASS_ID)))).status);
        verify(db, never()).run(contains("class_membership"), any(Object[].class));
    }

    @Test
    void auditExportNeutralizesCsvFormulaInjection() {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", 1L);
        row.put("action", "CLASS_UPDATE");
        row.put("targetType", "CLASS");
        row.put("target", CLASS_ID);
        row.put("reason", "=CMD|' /C calc'!A0");
        row.put("result", "SUCCESS");
        row.put("created", "2026-12-09T00:00:00Z");
        row.put("classId", CLASS_ID);
        row.put("className", "计科1班");
        row.put("actor", "超级管理员");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of(row));

        var response = admin.exportAudit("", "", "", "", "");
        String csv = new String(Objects.requireNonNull(response.getBody()), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF时间,操作人,操作类型"));
        assertTrue(csv.contains("'=CMD|"));
    }
}
