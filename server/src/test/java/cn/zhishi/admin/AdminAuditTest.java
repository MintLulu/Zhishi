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
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 操作审计模块 {@link Admin#audit}/{@link Admin#exportAudit} 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>支撑测试目标「操作审计用于记录管理端操作，支持按照时间、操作类型和操作者筛选，并导出
 * 全部或筛选后的日志；审计日志只允许追加，不能修改或删除，禁止包含密码、Token 和 API Key 明文」。
 *
 * <p>判定点集中在 {@code audit()} 的 {@code limit} 夹逼、{@code exportAudit()} 的分页循环，
 * 以及私有 {@code queryAudit()} 的八个筛选分支（操作类型 / 操作人 / 班级 / 起止时间）与
 * 输入校验（操作类型长度 / 操作人长度 / 班级 UUID / 日期格式 / 日期先后）。筛选逻辑最终落到
 * 一条只读 {@code SELECT} 上，因此「只追加、不可改删、不含明文密钥」通过断言 SQL 形态与
 * 列清单验证。
 *
 * <pre>
 * 方法            V(G)  独立路径                                  测试用例
 * audit()           2  A1..A2（requireSuper 门禁 + 正常）          audit* (11)
 * exportAudit()     3  E1..E3（门禁 + 单页 + 多页）               export* (4)
 * queryAudit()      9  Q1..Q9（8 个筛选/校验分支）                 auditFilters* (7)
 * </pre>
 */
class AdminAuditTest {
    private static final String ADMIN_ID = "00000000-0000-0000-0000-000000000009";
    private static final String TEACHER_ID = "00000000-0000-0000-0000-000000000020";
    private static final String CLASS_ID = "00000000-0000-0000-0000-000000000010";

    private final Store db = mock(Store.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final Materials materials = mock(Materials.class);
    private final CredentialsIssuer credentials = mock(CredentialsIssuer.class);
    private final Admin admin = new Admin(db, scope, materials, credentials);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void auth(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private static Map<String, Object> auditRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("created", "2026-01-01T00:00:00Z");
        row.put("actor", "管理员");
        row.put("action", "USER_DELETE");
        row.put("targetType", "USER");
        row.put("target", "id-1");
        row.put("className", "一班");
        row.put("result", "SUCCESS");
        row.put("reason", "违规");
        return row;
    }

    // ─── 门禁 requireSuper()：V(G)=2 ───

    @Test
    @DisplayName("审计门禁 A1：非超级管理员 → 403 仅超级管理员可执行此操作")
    void auditRejectsNonAdmin() {
        for (String role : List.of("TEACHER", "STUDENT")) {
            auth("TEACHER".equals(role) ? TEACHER_ID : "00000000-0000-0000-0000-000000000030", role);

            ApiProblem problem = assertThrows(ApiProblem.class,
                () -> admin.audit("", "", "", "", "", 200));

            assertEquals(403, problem.status);
            assertEquals("FORBIDDEN", problem.code);
            assertEquals("仅超级管理员可执行此操作", problem.getMessage());
        }
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("导出门禁 E1：非超级管理员导出 → 403")
    void exportRejectsNonAdmin() {
        auth(TEACHER_ID, "TEACHER");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.exportAudit("", "", "", "", ""));

        assertEquals(403, problem.status);
        verifyNoInteractions(db);
    }

    // ─── audit()：V(G)=2（limit 夹逼） ───

    @Test
    @DisplayName("审计列表 A2：limit 下限夹逼到 1（limit=0 / 负数）")
    void auditClampsLimitToMinimumOne() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "", "", 0);
        Object[] args = captureArgs();

        assertEquals(1, args[0], "limit=0 应夹逼到 1");
        assertEquals(0, args[1], "offset 应为 0");
    }

    @Test
    @DisplayName("审计列表 A2b：limit 在区间内原样透传（limit=500）")
    void auditPassesThroughMidLimit() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "", "", 500);
        Object[] args = captureArgs();

        assertEquals(500, args[0]);
        assertEquals(0, args[1]);
    }

    @Test
    @DisplayName("审计列表 A2c：limit 上限夹逼到 1000（limit=2000）")
    void auditClampsLimitToMaximum1000() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "", "", 2000);
        Object[] args = captureArgs();

        assertEquals(1000, args[0]);
        assertEquals(0, args[1]);
    }

    // ─── queryAudit() 筛选分支：V(G)=9 ───

    @Test
    @DisplayName("审计筛选 Q1：无任何筛选 → 基础查询（仅连接 + 排序 + 分页，无 WHERE 过滤）")
    void auditNoFiltersProducesBaseQuery() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "", "", 200);

        String sql = captureSql();
        assertTrue(sql.contains("FROM audit s JOIN app_user a ON a.id=s.actor_id"), "审计应联表操作者");
        assertTrue(sql.contains("LEFT JOIN school_class c ON c.id=s.class_id"));
        assertTrue(sql.contains("ORDER BY s.id DESC LIMIT ? OFFSET ?"));
        assertFalse(sql.contains(" AND s.action=?"), "无操作类型筛选不应追加条件");
        assertFalse(sql.contains(" AND s.class_id=?"), "无班级筛选不应追加条件");
        assertFalse(sql.contains(" AND s.created_at"), "无时间筛选不应追加条件");
    }

    @Test
    @DisplayName("审计筛选 Q2：按操作类型筛选 → 追加 s.action=? 精确匹配")
    void auditFiltersByAction() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("USER_DELETE", "", "", "", "", 200);

        String sql = captureSql();
        Object[] args = captureArgs();
        assertTrue(sql.contains(" AND s.action=?"));
        assertEquals("USER_DELETE", args[0]);
    }

    @Test
    @DisplayName("审计筛选 Q3：按操作者筛选 → 追加 display_name/account_norm 模糊匹配（两个占位符）")
    void auditFiltersByActor() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "张三", "", "", "", 200);

        String sql = captureSql();
        Object[] args = captureArgs();
        assertTrue(sql.contains("AND (LOCATE(?,a.display_name)>0 OR LOCATE(?,a.account_norm)>0)"));
        assertEquals("张三", args[0]);
        assertEquals("张三", args[1]);
    }

    @Test
    @DisplayName("审计筛选 Q4：按班级筛选 → 追加 s.class_id=?（校验 UUID）")
    void auditFiltersByClass() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", CLASS_ID, "", "", 200);

        String sql = captureSql();
        Object[] args = captureArgs();
        assertTrue(sql.contains(" AND s.class_id=?"));
        assertEquals(CLASS_ID, args[0]);
    }

    @Test
    @DisplayName("审计筛选 Q5：按时间范围筛选 → 追加 created_at 的 >= 与 < 边界")
    void auditFiltersByDateRange() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "2026-01-01", "2026-01-31", 200);

        String sql = captureSql();
        Object[] args = captureArgs();
        assertTrue(sql.contains(" AND s.created_at>=?"));
        assertTrue(sql.contains(" AND s.created_at<?"));
        assertEquals(Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")), args[0]);
        assertEquals(Timestamp.from(Instant.parse("2026-02-01T00:00:00Z")), args[1]);
    }

    @Test
    @DisplayName("审计筛选 Q6：操作类型超 48 字符 → 400 VALIDATION_ERROR")
    void auditRejectsOversizedAction() {
        auth(ADMIN_ID, "ADMIN");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.audit("X".repeat(49), "", "", "", "", 200));

        assertEquals(400, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("审计筛选 Q7：操作者超 80 字符 → 400")
    void auditRejectsOversizedActor() {
        auth(ADMIN_ID, "ADMIN");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.audit("", "X".repeat(81), "", "", "", 200));

        assertEquals(400, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("审计筛选 Q8：班级 ID 非法 UUID → 400")
    void auditRejectsInvalidClassId() {
        auth(ADMIN_ID, "ADMIN");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.audit("", "", "not-a-uuid", "", "", 200));

        assertEquals(400, problem.status);
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("审计筛选 Q9：日期格式非法 → 400 开始日期格式无效")
    void auditRejectsInvalidDate() {
        auth(ADMIN_ID, "ADMIN");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.audit("", "", "", "2026-13-99", "", 200));

        assertEquals(400, problem.status);
        assertTrue(problem.getMessage().contains("格式无效"));
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("审计筛选 Q9c：结束日期格式非法 → 400")
    void auditRejectsInvalidToDate() {
        auth(ADMIN_ID, "ADMIN");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.audit("", "", "", "", "2026-13-99", 200));

        assertEquals(400, problem.status);
        assertTrue(problem.getMessage().contains("格式无效"));
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("审计筛选 Q9b：开始日期晚于结束日期 → 400")
    void auditRejectsReversedDateRange() {
        auth(ADMIN_ID, "ADMIN");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> admin.audit("", "", "", "2026-12-31", "2026-01-01", 200));

        assertEquals(400, problem.status);
        assertEquals("开始日期不能晚于结束日期", problem.getMessage());
        verifyNoInteractions(db);
    }

    // ─── 只追加 / 不含明文密钥 / 时间戳格式化 ───

    @Test
    @DisplayName("审计只追加 A3：仅执行只读 SELECT，无任何写操作")
    void auditIsAppendOnlyReadOnly() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "", "", 200);

        String sql = captureSql();
        assertTrue(sql.trim().startsWith("SELECT"), "审计查询必须为只读 SELECT");
        assertFalse(sql.toUpperCase().contains("UPDATE"), "审计日志不可修改");
        assertFalse(sql.toUpperCase().contains("DELETE"), "审计日志不可删除");
        assertFalse(sql.toUpperCase().contains("INSERT"), "审计日志不可通过查询改写");
        verify(db, never()).run(anyString(), any(Object[].class));
        verify(db, never()).row(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("审计列清单 A4：不读取密码、Token、API Key 等明文敏感字段")
    void auditQueryExcludesSensitiveColumns() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());

        admin.audit("", "", "", "", "", 200);

        String sql = captureSql().toLowerCase();
        assertFalse(sql.contains("password"), "不得读取密码");
        assertFalse(sql.contains("token"), "不得读取 Token");
        assertFalse(sql.contains("api_key"), "不得读取 API Key");
        assertFalse(sql.contains("secret"), "不得读取密钥");
    }

    @Test
    @DisplayName("审计列表 A5：时间戳格式化为 ISO-8601 字符串")
    void auditFormatsTimestampsToIso() {
        auth(ADMIN_ID, "ADMIN");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("created", Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
        row.put("action", "USER_DELETE");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of(row));

        @SuppressWarnings("unchecked")
        var result = (List<Map<String, Object>>) admin.audit("", "", "", "", "", 200);

        assertEquals("2026-01-01T00:00:00Z", result.get(0).get("created"));
    }

    // ─── exportAudit()：V(G)=3（门禁 / 单页 / 多页） ───

    @Test
    @DisplayName("导出 E2：单页日志 → 生成带 BOM 与表头的 CSV，并携带附件头")
    void exportBuildsCsvFromSinglePage() {
        auth(ADMIN_ID, "ADMIN");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of(auditRow()));

        ResponseEntity<byte[]> response = admin.exportAudit("", "", "", "", "");

        String csv = new String(response.getBody(), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"), "CSV 应带 BOM 以兼容 Excel");
        assertTrue(csv.contains("时间,操作人,操作类型,目标类型,目标ID,班级,结果,原因"), "应包含表头");
        assertTrue(csv.contains("2026-01-01T00:00:00Z,管理员,USER_DELETE,USER,id-1,一班,SUCCESS,违规"),
            "应包含审计行数据");
        assertEquals("attachment; filename=\"audit-log.csv\"",
            response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION));
        assertEquals(MediaType.parseMediaType("text/csv; charset=UTF-8"), response.getHeaders().getContentType());
        verify(db, times(1)).list(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("导出 E3：多页日志 → 分页拉取直到不足 1000 条，并合并导出")
    void exportPaginatesAcrossPages() {
        auth(ADMIN_ID, "ADMIN");
        List<Map<String, Object>> page1 = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            Map<String, Object> row = auditRow();
            row.put("reason", "第" + i + "条");
            page1.add(row);
        }
        Map<String, Object> tail = auditRow();
        tail.put("reason", "第1000条");
        when(db.list(anyString(), any(Object[].class))).thenReturn(page1, List.of(tail));

        ResponseEntity<byte[]> response = admin.exportAudit("", "", "", "", "");

        String csv = new String(response.getBody(), StandardCharsets.UTF_8);
        verify(db, times(2)).list(anyString(), any(Object[].class));
        assertTrue(csv.contains("第999条"), "应包含首页末尾数据");
        assertTrue(csv.contains("第1000条"), "应包含第二页数据");
    }

    @Test
    @DisplayName("导出 E4：CSV 单元格转义（公式注入前缀 + 逗号/引号/换行引用），且表头不含敏感字段")
    void exportEscapesCsvCellsAndExcludesSensitiveColumns() {
        auth(ADMIN_ID, "ADMIN");
        Map<String, Object> row = auditRow();
        row.put("reason", "=HYPERLINK(\"http://evil\")");
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of(row));

        ResponseEntity<byte[]> response = admin.exportAudit("", "", "", "", "");

        String csv = new String(response.getBody(), StandardCharsets.UTF_8);
        assertTrue(csv.contains("'=HYPERLINK(\"\"http://evil\"\")"),
            "以 = 开头的单元格应加撇号防止公式注入，内部引号应转义");
        assertFalse(csv.toLowerCase().contains("password"), "导出表头不得包含密码列");
        assertFalse(csv.toLowerCase().contains("token"), "导出表头不得包含 Token 列");
        assertFalse(csv.toLowerCase().contains("api_key"), "导出表头不得包含 API Key 列");
    }

    // ─── helpers ───

    private String captureSql() {
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), any(Object[].class));
        return sql.getValue();
    }

    private Object[] captureArgs() {
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(db).list(anyString(), args.capture());
        return args.getValue();
    }
}
