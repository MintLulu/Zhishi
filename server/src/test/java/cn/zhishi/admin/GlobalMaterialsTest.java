package cn.zhishi.admin;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GlobalMaterialsTest {
    private final Store db=mock(Store.class);
    private final PlatformTransactionManager transactions=mock(PlatformTransactionManager.class);
    private final GlobalMaterials controller=new GlobalMaterials(db,transactions);

    @BeforeEach void admin() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("admin-1","ADMIN","ACTIVE",false),null,List.of()));
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void listsOnlyClassMaterialsAndFiltersByClassCourseNumberAndTitle() {
        when(db.list(anyString(),any(Object[].class))).thenReturn(List.of(Map.of("id","00000000-0000-0000-0000-000000000004","className","Class A",
            "courseName","Biology","courseNo","BIO-01","classCode","CLS-01","version",3)));
        var result=controller.list("00000000-0000-0000-0000-000000000010","BIO-01","cell");
        assertEquals("Class A",result.getFirst().get("className"));
        assertEquals("Biology",result.getFirst().get("courseName"));
        assertEquals("BIO-01",result.getFirst().get("courseNo"));
        assertEquals("CLS-01",result.getFirst().get("classCode"));
        assertEquals(3,result.getFirst().get("version"));
        var sql=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(),eq("00000000-0000-0000-0000-000000000010"),eq("BIO-01"),eq("%cell%"));
        assertTrue(sql.getValue().contains("m.source_type='TEACHER_CLASS'"));
        assertTrue(sql.getValue().contains("m.state<>'DELETED'"));
        assertTrue(sql.getValue().contains("c.course_no=?"));
        assertTrue(sql.getValue().contains("m.title LIKE ?"));
        assertTrue(sql.getValue().contains("school_class"));
        assertTrue(sql.getValue().contains("s.class_code AS classCode"));
    }

    @Test void teacherCannotReadGlobalMaterials() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("teacher-1","TEACHER","ACTIVE",false),null,List.of()));
        var error=assertThrows(ApiProblem.class,()->controller.list(null,null,null));
        assertEquals(403,error.status);
        verifyNoInteractions(db);
    }

    @Test void batchDeleteSoftDeletesAndAuditsEachSuccessfulMaterialAndReportsRepeatedDelete() {
        when(db.row(contains("FROM material"),eq("00000000-0000-0000-0000-000000000001"))).thenReturn(Map.of("classId","00000000-0000-0000-0000-000000000010",
            "sourceType","TEACHER_CLASS","state","ACTIVE"));
        when(db.row(contains("FROM material"),eq("00000000-0000-0000-0000-000000000002"))).thenReturn(Map.of("classId","00000000-0000-0000-0000-000000000011",
            "sourceType","TEACHER_CLASS","state","DELETED"));
        when(db.run(startsWith("UPDATE material SET state='DELETED'"),eq("00000000-0000-0000-0000-000000000001"))).thenReturn(1);
        var results=(List<?>)controller.batchDelete(Map.of("ids",List.of("00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002","00000000-0000-0000-0000-000000000003"),"reason","清理重复材料")).get("items");
        var first=(Map<?,?>)results.get(0);
        var second=(Map<?,?>)results.get(1);
        var third=(Map<?,?>)results.get(2);
        assertEquals(3,results.size());
        assertTrue((Boolean)first.get("success"));
        assertFalse((Boolean)second.get("success"));
        assertTrue(second.get("message").toString().contains("已删除"));
        assertFalse((Boolean)third.get("success"));
        verify(db).run(startsWith("UPDATE material SET state='DELETED'"),eq("00000000-0000-0000-0000-000000000001"));
        verify(db).run(contains("INSERT INTO audit"),eq("admin-1"),eq("MATERIAL_DELETE"),eq("MATERIAL"),eq("00000000-0000-0000-0000-000000000001"),eq("清理重复材料"),eq("00000000-0000-0000-0000-000000000010"),eq("SUCCESS"));
    }

    @Test void batchDeleteRequiresAndAuditsTheSubmittedReason() {
        String id="00000000-0000-0000-0000-000000000008";
        var missing=assertThrows(ApiProblem.class,()->controller.batchDelete(Map.of("ids",List.of(id))));
        assertEquals(400,missing.status);
        when(db.row(anyString(),eq(id))).thenReturn(Map.of("classId","00000000-0000-0000-0000-000000000010",
            "sourceType","TEACHER_CLASS","state","ACTIVE"));
        when(db.run(startsWith("UPDATE material SET state='DELETED'"),eq(id))).thenReturn(1);
        controller.batchDelete(Map.of("ids",List.of(id),"reason","按要求清理"));
        verify(db).run(contains("INSERT INTO audit"),eq("admin-1"),eq("MATERIAL_DELETE"),eq("MATERIAL"),eq(id),
            eq("按要求清理"),eq("00000000-0000-0000-0000-000000000010"),eq("SUCCESS"));
    }

    @Test void malformedIdReturnsItsOwnFailureAndDoesNotBlockValidItems() {
        String valid="00000000-0000-0000-0000-000000000009";
        when(db.row(anyString(),eq(valid))).thenReturn(Map.of("classId","00000000-0000-0000-0000-000000000010",
            "sourceType","TEACHER_CLASS","state","ACTIVE"));
        when(db.run(startsWith("UPDATE material SET state='DELETED'"),eq(valid))).thenReturn(1);
        var items=(List<?>)controller.batchDelete(Map.of("ids",List.of("bad-id",valid),"reason","批量清理" )).get("items");
        var bad=(Map<?,?>)items.get(0);
        var good=(Map<?,?>)items.get(1);
        assertEquals(2,items.size());
        assertFalse((Boolean)bad.get("success"));
        assertEquals("bad-id",bad.get("id"));
        assertTrue(bad.get("message").toString().contains("格式"));
        assertTrue((Boolean)good.get("success"));
        verify(db).run(startsWith("UPDATE material SET state='DELETED'"),eq(valid));
    }

    @Test void recoverableDatabaseErrorReturnsFailureAndLaterItemsStillRun() {
        String failed="00000000-0000-0000-0000-000000000012";
        String valid="00000000-0000-0000-0000-000000000013";
        when(db.row(anyString(),eq(failed))).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("transient"));
        when(db.row(anyString(),eq(valid))).thenReturn(Map.of("classId","00000000-0000-0000-0000-000000000010",
            "sourceType","TEACHER_CLASS","state","ACTIVE"));
        when(db.run(startsWith("UPDATE material SET state='DELETED'"),eq(valid))).thenReturn(1);
        var items=(List<?>)controller.batchDelete(Map.of("ids",List.of(failed,valid),"reason","批量清理" )).get("items");
        var failedItem=(Map<?,?>)items.get(0);
        var validItem=(Map<?,?>)items.get(1);
        assertEquals(2,items.size());
        assertFalse((Boolean)failedItem.get("success"));
        assertTrue(failedItem.get("message").toString().length()>0);
        assertTrue((Boolean)validItem.get("success"));
        verify(db).run(startsWith("UPDATE material SET state='DELETED'"),eq(valid));
    }
    @Test void teacherCannotBatchDelete() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser("teacher-1","TEACHER","ACTIVE",false),null,List.of()));
        var error=assertThrows(ApiProblem.class,()->controller.batchDelete(Map.of("ids",List.of("00000000-0000-0000-0000-000000000004"))));
        assertEquals(403,error.status);
        verifyNoInteractions(db,transactions);
    }
}
