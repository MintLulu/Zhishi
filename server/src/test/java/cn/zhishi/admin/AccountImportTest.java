package cn.zhishi.admin;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AccountImportTest {
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";

    private final Store db = mock(Store.class);
    private final CredentialsIssuer credentials = mock(CredentialsIssuer.class);
    private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
    private final AccountImport controller = new AccountImport(db, credentials, txManager);

    @BeforeEach
    void setup() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser("admin-1", "ADMIN", "ACTIVE", false), null, List.of()));
        when(credentials.issue()).thenReturn(new CredentialsIssuer.Issued("tok-1", "hash-1", "digest-1"));
        when(txManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void teacherCannotCallAccountImport() {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser("t-1", "TEACHER", "ACTIVE", false), null, List.of()));
        var ex = assertThrows(ApiProblem.class, () -> controller.importStudents(Map.of("rows", List.of(Map.of("account", "s1", "displayName", "学生1")))));
        assertEquals(403, ex.status);
        verifyNoInteractions(db);
    }

    @Test
    void importsValidRowsRejectsDuplicatesUnknownClassAndExistingAccounts() {
        when(db.find(contains("FROM school_class"), eq("CLS01"))).thenReturn(Optional.of(Map.of("id", CLASS_ID, "status", "ACTIVE")));
        when(db.find(contains("FROM school_class"), eq("BADCODE"))).thenReturn(Optional.empty());
        when(db.run(contains("INSERT INTO app_user"), anyString(), eq("existing_stu"), anyString(), anyString(), anyString(), eq("STUDENT")))
            .thenThrow(new DataIntegrityViolationException("duplicate"));

        var res = controller.importStudents(Map.of("rows", List.of(
            Map.of("rowNo", 2, "account", "stu_ok", "displayName", "张三", "classCodes", List.of("cls01")),
            Map.of("rowNo", 3, "account", "stu_ok", "displayName", "重复行"),
            Map.of("rowNo", 4, "account", "stu_bad_cls", "displayName", "李四", "classCodes", "BADCODE"),
            Map.of("rowNo", 5, "account", "existing_stu", "displayName", "王五"),
            Map.of("rowNo", 6, "account", "", "displayName", "缺账号")
        )));

        assertEquals(5, res.get("total"));
        assertEquals(1, res.get("succeeded"));
        assertEquals(4, res.get("failed"));
        assertFalse(res.containsKey("initialPassword"));

        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) res.get("items");
        assertEquals("tok-1", items.get(0).get("setupToken"));
        assertEquals(true, items.get(0).get("success"));
        assertEquals(false, items.get(1).get("success"));
        assertTrue(items.get(1).get("message").toString().contains("重复用户名"));
        assertEquals(false, items.get(2).get("success"));
        assertTrue(items.get(2).get("message").toString().contains("BADCODE"));
        assertEquals(false, items.get(3).get("success"));
        assertTrue(items.get(3).get("message").toString().contains("已存在"));
        assertEquals(false, items.get(4).get("success"));

        // 确认角色固定为 STUDENT 且未知班级行未写入 app_user
        verify(db).run(contains("INSERT INTO app_user"), anyString(), eq("stu_ok"), eq("张三"), eq("hash-1"), eq("digest-1"), eq("STUDENT"));
        verify(db).run(contains("INSERT INTO class_membership"), anyString(), eq(CLASS_ID), anyString());
        verify(db, never()).run(contains("INSERT INTO app_user"), anyString(), eq("stu_bad_cls"), any(), any(), any());
    }

    @Test
    void teacherImportFixesRoleToTeacherEvenIfPayloadContainsRole() {
        var res = controller.importTeachers(Map.of("rows", List.of(
            Map.of("rowNo", 2, "account", "teacher_new", "displayName", "赵老师", "role", "ADMIN")
        )));
        assertEquals(1, res.get("succeeded"));
        verify(db).run(contains("INSERT INTO app_user"), anyString(), eq("teacher_new"), eq("赵老师"), eq("hash-1"), eq("digest-1"), eq("TEACHER"));
    }
}
