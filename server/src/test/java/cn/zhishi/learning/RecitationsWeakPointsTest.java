package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 薄弱点模块 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>依据需求「薄弱点模块用于展示学生近期评为 MISSED 或 UNSURE 的知识点」，覆盖
 * {@link Recitations#weakPoints}，验证以下契约：
 * <ol>
 *   <li>薄弱点按<strong>最近一次已完成复述</strong>的最终自评结果判断（每个知识点只取最新一条
 *       {@code rank_no=1}，并列时按复述 id 兜底排序）；</li>
 *   <li>仅 {@code MISSED / UNSURE} 计入薄弱点，{@code MASTERED} 与草稿自评不参与统计
 *       （SQL 限定 {@code r.state='COMPLETED'}，草稿被排除）；</li>
 *   <li>结果展示来源材料及版本（materialId / materialTitle / versionId / version），并携带
 *       knowledgePointId / reviewId 供学生进入相应知识点练习或复述；</li>
 *   <li>班级作用域：携带合法 classId 时先做班级权限校验（{@code scope.require}），再按班级过滤；</li>
 *   <li>分页：page ≥ 1、1 ≤ size ≤ 100，超出抛 400；</li>
 *   <li>行内时间戳值（lastAssessedAt）统一转为 ISO-8601 文本，其余值原样保留。</li>
 * </ol>
 *
 * <p>约定：每个「判定节点」（会改变控制流走向、或会抛异常的校验点）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}。判定节点：
 * <pre>
 * D1  classId 是否为空（classId == null || classId.isBlank()）→ 决定是否进入格式校验
 * D2  classId 格式校验（identifier，非法抛 400）
 * D3  是否有班级作用域（classroom != null）→ 决定是否做权限校验
 * D4  班级权限校验（scope.require，无权抛 403）
 * D5  分页参数是否合法（page&lt;1 || size&lt;1 || size&gt;100，非法抛 400）
 * D6  行值是否时间戳（value instanceof Timestamp）→ 转 ISO / 保持原值
 * </pre>
 *
 * <pre>
 * 模块        V(G)  独立路径      测试用例
 * weakPoints    7  W1..W7       weakPointsListsLatestMissedOrUnsureWithSourceMaterialAndVersion、
 *                                blankClassIdIsTreatedAsNoClassScope、
 *                                weakPointsScopedToClassPassesScopeFilter、
 *                                weakPointsRejectsMalformedClassId、
 *                                weakPointsRejectsOutsiderClass、
 *                                weakPointsRejectsInvalidPagination、
 *                                weakPointsPaginatesAndKeepsNonTimestampValues
 * </pre>
 *
 * <p>SQL 级过滤（草稿不参与 / 最近一次 / MISSED·UNSURE / 来源材料与版本）由
 * {@code db.list} 的下推 SQL 实现，这里通过断言 SQL 片段与入参来覆盖「最近一次已完成复述」
 * 「来源材料及版本」契约；时间戳转换由 W1/W7 分别覆盖 D6 的 T/F 两条边。
 */
class RecitationsWeakPointsTest {
    private static final String LEARNER = "00000000-0000-0000-0000-000000000001";
    private static final String CLASS = "11111111-1111-4111-8111-111111111111";
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String RECITATION = "33333333-3333-4333-8333-333333333333";
    private static final String REVIEW = "44444444-4444-4444-8444-444444444444";

    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = mock(Reviews.class);
    private final ExpressionAnalysis analysis = mock(ExpressionAnalysis.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final Recitations recitations = new Recitations(db, materials, reviews, analysis, scope);

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 独立路径 W1..W7 ───

    @Test
    @DisplayName("薄弱点 W1：返回本人最近一次 MISSED/UNSURE 知识点，含来源材料与版本，时间戳转 ISO")
    void weakPointsListsLatestMissedOrUnsureWithSourceMaterialAndVersion() {
        // Given 无 classId → 无班级作用域；两行分别 MISSED / UNSURE
        login(LEARNER, "STUDENT");
        Timestamp assessed = new Timestamp(1_700_000_000_000L);
        when(db.list(anyString(), eq(LEARNER), isNull())).thenReturn(List.of(
            weakPointRow("p1", "点一", "MISSED", assessed, 2, "m1"),
            weakPointRow("p2", "点二", "UNSURE", assessed, 3, "m1")));

        // When
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) recitations.weakPoints(null, 1, 20);

        // Then 分页元信息与总数
        assertEquals(1, result.get("page"));
        assertEquals(20, result.get("size"));
        assertEquals(2, result.get("total"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertEquals(2, items.size());
        // 时间戳转 ISO-8601
        assertEquals(assessed.toInstant().toString(), items.get(0).get("lastAssessedAt"));
        // 知识点与最终自评结果
        assertEquals("p1", items.get(0).get("knowledgePointId"));
        assertEquals("点一", items.get(0).get("pointText"));
        assertEquals("MISSED", items.get(0).get("latestResult"));
        // 来源材料及版本
        assertEquals("m1", items.get(0).get("materialId"));
        assertEquals("材料-m1", items.get(0).get("materialTitle"));
        assertEquals(VERSION, items.get(0).get("versionId"));
        assertEquals(2, items.get(0).get("version"));

        // SQL 契约：仅已完成复述、仅最近一次、仅 MISSED/UNSURE、含来源材料与版本、可进入练习/复述
        verify(db).list(sqlContaining(
            "r.state='COMPLETED'", "r.deleted=FALSE",
            "PARTITION BY p.id", "rank_no=1",
            "latestResult IN ('MISSED','UNSURE')",
            "m.id AS materialId", "v.title AS materialTitle", "v.id AS versionId", "v.version_no AS version",
            "p.id AS knowledgePointId", "review.id AS reviewId"),
            eq(LEARNER), isNull());
    }

    @Test
    @DisplayName("薄弱点 W2：空白 classId 视为无班级作用域，不触发班级权限校验")
    void blankClassIdIsTreatedAsNoClassScope() {
        login(LEARNER, "STUDENT");
        when(db.list(anyString(), eq(LEARNER), isNull())).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) recitations.weakPoints("   ", 1, 20);

        assertEquals(0, result.get("total"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertTrue(items.isEmpty());
        verify(db).list(anyString(), eq(LEARNER), isNull());
        verify(scope, never()).require(anyString());
    }

    @Test
    @DisplayName("薄弱点 W3：合法 classId 触发班级作用域，按班级过滤返回")
    void weakPointsScopedToClassPassesScopeFilter() {
        login(LEARNER, "STUDENT");
        when(db.list(anyString(), eq(LEARNER), eq(CLASS))).thenReturn(List.of(
            weakPointRow("p1", "点一", "UNSURE", null, 1, "m1")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) recitations.weakPoints(CLASS, 1, 20);

        verify(scope).require(CLASS);
        verify(db).list(sqlContaining("COALESCE(m.class_id,m.context_class_id)=?"), eq(LEARNER), eq(CLASS));
        assertEquals(1, result.get("total"));
    }

    @Test
    @DisplayName("薄弱点 W4：classId 非法 UUID → 400 VALIDATION_ERROR")
    void weakPointsRejectsMalformedClassId() {
        login(LEARNER, "STUDENT");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.weakPoints("not-a-uuid", 1, 20));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertEquals("classId 格式无效", problem.getMessage());
        verify(db, never()).list(anyString(), any(), any());
        verify(scope, never()).require(anyString());
    }

    @Test
    @DisplayName("薄弱点 W5：无班级访问权限 → 403 CLASS_ACCESS_DENIED")
    void weakPointsRejectsOutsiderClass() {
        login(LEARNER, "STUDENT");
        doThrow(new ApiProblem(403, "CLASS_ACCESS_DENIED", "没有该班级的访问权限"))
            .when(scope).require(CLASS);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.weakPoints(CLASS, 1, 20));

        assertEquals(403, problem.status);
        assertEquals("CLASS_ACCESS_DENIED", problem.code);
        verify(db, never()).list(anyString(), any(), any());
    }

    @Test
    @DisplayName("薄弱点 W6：分页参数非法（page<1 / size<1 / size>100）→ 400")
    void weakPointsRejectsInvalidPagination() {
        login(LEARNER, "STUDENT");

        ApiProblem pageTooSmall = assertThrows(ApiProblem.class, () -> recitations.weakPoints(null, 0, 20));
        ApiProblem sizeTooSmall = assertThrows(ApiProblem.class, () -> recitations.weakPoints(null, 1, 0));
        ApiProblem sizeTooBig = assertThrows(ApiProblem.class, () -> recitations.weakPoints(null, 1, 101));

        for (ApiProblem problem : List.of(pageTooSmall, sizeTooSmall, sizeTooBig)) {
            assertEquals(400, problem.status);
            assertEquals("VALIDATION_ERROR", problem.code);
            assertEquals("分页参数无效", problem.getMessage());
        }
        verify(db, never()).list(anyString(), any(), any());
    }

    @Test
    @DisplayName("薄弱点 W7：分页切片生效，非时间戳值原样保留")
    void weakPointsPaginatesAndKeepsNonTimestampValues() {
        login(LEARNER, "STUDENT");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            rows.add(weakPointRow("p" + i, "点" + i, i % 2 == 0 ? "MISSED" : "UNSURE", null, i + 1, "m1"));
        }
        when(db.list(anyString(), eq(LEARNER), isNull())).thenReturn(rows);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) recitations.weakPoints(null, 2, 2);

        assertEquals(2, result.get("page"));
        assertEquals(2, result.get("size"));
        assertEquals(5, result.get("total")); // 总数不受分页影响

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");
        assertEquals(2, items.size());
        assertEquals("p2", items.get(0).get("knowledgePointId"));
        assertEquals("p3", items.get(1).get("knowledgePointId"));
        // 非时间戳值（Integer version）原样保留
        assertEquals(3, items.get(0).get("version"));
        assertEquals(4, items.get(1).get("version"));
        // 非时间戳（null）保持 null
        assertNull(items.get(0).get("lastAssessedAt"));
    }

    @Test
    @DisplayName("薄弱点：分页上界 size=100 合法，page=1 合法")
    void weakPointsAcceptsPaginationBoundaries() {
        login(LEARNER, "STUDENT");
        when(db.list(anyString(), eq(LEARNER), isNull())).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) recitations.weakPoints(null, 1, 100);

        assertEquals(100, result.get("size"));
        assertEquals(0, result.get("total"));
    }

    // ─── helpers ───

    private static Map<String, Object> weakPointRow(String pointId, String pointText, String result,
                                                    Timestamp assessedAt, int version, String materialId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("knowledgePointId", pointId);
        row.put("pointText", pointText);
        row.put("materialId", materialId);
        row.put("materialTitle", "材料-" + materialId);
        row.put("versionId", VERSION);
        row.put("version", version);
        row.put("pointIndex", 0);
        row.put("reviewId", REVIEW);
        row.put("latestResult", result);
        row.put("lastAssessedAt", assessedAt);
        row.put("lastRecitationId", RECITATION);
        return row;
    }

    private static String sqlContaining(String... fragments) {
        return argThat(sql -> {
            for (String fragment : fragments) {
                if (!sql.contains(fragment)) return false;
            }
            return true;
        });
    }
}
