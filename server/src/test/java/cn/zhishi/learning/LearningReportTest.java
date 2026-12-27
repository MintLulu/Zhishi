package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import cn.zhishi.workspace.Preferences;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 学习报告模块 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>被测类 {@link Overview}（个人学习摘要）、{@link Activity}（学习报告 / 学习历史趋势）与
 * {@link cn.zhishi.workspace.Preferences}（学习历史明细 {@code history} 与数据导出 {@code export}），
 * 对应需求：学习报告用于展示<strong>学生个人</strong>学习摘要、学习报告和学习历史，统计复述、自习、复习等
 * 个人学习情况；报告与导出采用<strong>相同统计口径</strong>，导出内容只包含当前学生有权取得的学习数据，
 * 不得包含其他用户数据、密钥与会话凭据。
 *
 * <p>约定：每个「判定节点」（会改变控制流走向的 {@code if}、或会抛异常的校验调用）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}；复合判定（{@code &&}/{@code ||}）在条件组合覆盖表中拆为简单条件。
 *
 * <pre>
 * 端点/方法               V(G)  独立路径     测试用例
 * Overview.overview        1  O1          overviewAggregatesPersonalStats
 * Activity.learning        2  L1..L2      learningReturnsDailyWindowAndTotals、learningSupportsThirtyAndNinetyDays、
 *                                          learningRejectsUnsupportedPeriod
 * Activity.learningCourses 1  C1          learningCoursesReturnsDistribution
 * Activity.classroom       2  CL1..CL2    classroomReturnsClassActivity、classroomRejectsUnsupportedDays
 * Preferences.history      2  H1..H2      historyReturnsUnifiedRecords、historyRejectsPageBelowOne、
 *                                          historyRejectsPageAboveLimit
 * Preferences.export       2  E1..E2(+E3) exportSkipsAssessmentWhenNoRecitations、
 *                                          exportAttachesRatingsWhenRecitationsExist、exportContainsOnlyOwnLearningData
 * </pre>
 */
class LearningReportTest {
    private static final String LEARNER = "00000000-0000-0000-0000-000000000001";
    private static final String CLASS = "66666666-6666-4666-8666-666666666666";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final Store db = mock(Store.class);
    private final Overview overview = new Overview(db, "Asia/Shanghai");
    private final Activity activity = new Activity(db, "Asia/Shanghai");
    private final Preferences preferences = new Preferences(db);

    @BeforeEach
    void setup() {
        login(LEARNER, "STUDENT");
        // 默认空结果，避免未显式 stub 的查询返回 null；具体用例再以更精确的 matcher 覆盖。
        when(db.list(anyString(), any(Object[].class))).thenReturn(List.of());
        when(db.find(anyString(), any(Object[].class))).thenReturn(java.util.Optional.empty());
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private void selectClass(String classId) {
        var request = new MockHttpServletRequest("GET", "/api/v1/overview/activity");
        request.setAttribute(ClassScope.class.getName() + ".scope", classId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static long occurrences(String text, String needle) {
        if (text == null) return 0;
        long count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        return count;
    }

    // ─── 学习摘要 Overview.overview：V(G)=1（无分支，仅聚合本人统计） ───

    @Test
    @DisplayName("摘要 O1：按本人作用域聚合复述/自习/专注/到期/发帖统计")
    void overviewAggregatesPersonalStats() {
        when(db.count(startsWith("SELECT COUNT(*) FROM recitation"), eq(LEARNER))).thenReturn(5L);
        when(db.count(startsWith("SELECT COUNT(*) FROM studies"), eq(LEARNER))).thenReturn(3L);
        when(db.count(startsWith("SELECT COALESCE(SUM(confirmed_ms),0)"), eq(LEARNER))).thenReturn(120_000L);
        when(db.count(startsWith("SELECT COUNT(*) FROM reviews"), eq(LEARNER), any(LocalDate.class))).thenReturn(2L);
        when(db.count(startsWith("SELECT COUNT(*) FROM posts"), eq(LEARNER))).thenReturn(4L);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) overview.overview();

        assertEquals(5L, result.get("recitations"));
        assertEquals(3L, result.get("studies"));
        assertEquals(120_000L, result.get("focusMs"));
        assertEquals(2L, result.get("due"));
        assertEquals(4L, result.get("posts"));
        assertEquals(LocalDate.now(ZONE), result.get("today"));
        // 每条统计均以当前学生本人为作用域，绝不跨用户聚合
        verify(db).count(startsWith("SELECT COUNT(*) FROM recitation"), eq(LEARNER));
        verify(db).count(startsWith("SELECT COUNT(*) FROM studies"), eq(LEARNER));
        verify(db).count(startsWith("SELECT COALESCE(SUM(confirmed_ms),0)"), eq(LEARNER));
        verify(db).count(startsWith("SELECT COUNT(*) FROM reviews"), eq(LEARNER), any(LocalDate.class));
        verify(db).count(startsWith("SELECT COUNT(*) FROM posts"), eq(LEARNER));
    }

    // ─── 学习报告趋势 Activity.learning：V(G)=2（period 校验） ───

    @Test
    @DisplayName("报告趋势 L1：合法周期 7 天 → 逐日窗口 + pending/mastered 汇总")
    void learningReturnsDailyWindowAndTotals() {
        when(db.list(startsWith("WITH dates AS"), any(Object[].class))).thenReturn(List.of(
            Map.of("day", "2026-12-22", "recitations", 1L, "focusMs", 60_000L, "reviews", 2L),
            Map.of("day", "2026-12-23", "recitations", 0L, "focusMs", 0L, "reviews", 1L)));
        when(db.row(contains("FROM reviews WHERE owner_id=?"), eq(LEARNER)))
            .thenReturn(Map.of("pending", 4L, "mastered", 3L));

        Activity.LearningActivity result = activity.learning(7);

        assertEquals(2, result.days().size());
        assertEquals("2026-12-22", result.days().get(0).day());
        assertEquals(1L, result.days().get(0).recitations());
        assertEquals(60_000L, result.days().get(0).focusMs());
        assertEquals(2L, result.days().get(0).reviews());
        assertEquals(4L, result.pending());
        assertEquals(3L, result.mastered());
        // 逐日窗口应精确生成 7 个日期锚点
        verify(db).list(argThat(sql -> sql != null && sql.startsWith("WITH dates AS")
            && occurrences(sql, "SELECT ? AS day") == 7), any(Object[].class));
    }

    @Test
    @DisplayName("报告趋势 L1b：30 / 90 天同为合法周期 → 窗口锚点数随之变化")
    void learningSupportsThirtyAndNinetyDays() {
        when(db.list(startsWith("WITH dates AS"), any(Object[].class))).thenReturn(List.of());
        when(db.row(contains("FROM reviews WHERE owner_id=?"), eq(LEARNER)))
            .thenReturn(Map.of("pending", 0L, "mastered", 0L));

        assertDoesNotThrow(() -> activity.learning(30));
        assertDoesNotThrow(() -> activity.learning(90));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(db, times(2)).list(sql.capture(), any(Object[].class));
        List<String> queries = sql.getAllValues();
        assertEquals(30, occurrences(queries.get(0), "SELECT ? AS day"));
        assertEquals(90, occurrences(queries.get(1), "SELECT ? AS day"));
    }

    @Test
    @DisplayName("报告趋势 L2：周期不是 7/30/90 → 400 VALIDATION_ERROR")
    void learningRejectsUnsupportedPeriod() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> activity.learning(14));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertEquals("仅支持查看最近 7、30 或 90 天", problem.getMessage());
        verify(db, never()).list(anyString(), any(Object[].class));
        verify(db, never()).row(anyString(), any(Object[].class));
    }

    // ─── 课程复述分布 Activity.learningCourses：V(G)=1 ───

    @Test
    @DisplayName("课程分布 C1：按完成复述次数降序返回课程分布")
    void learningCoursesReturnsDistribution() {
        when(db.list(contains("GROUP BY course.name"), eq(LEARNER))).thenReturn(List.of(
            Map.of("course", "操作系统", "count", 7L),
            Map.of("course", "数据结构", "count", 3L)));

        List<Activity.CourseCount> result = activity.learningCourses();

        assertEquals(2, result.size());
        assertEquals("操作系统", result.get(0).course());
        assertEquals(7L, result.get(0).count());
        assertEquals("数据结构", result.get(1).course());
        assertEquals(3L, result.get(1).count());
        verify(db).list(contains("GROUP BY course.name"), eq(LEARNER));
    }

    // ─── 班级活动 Activity.classroom：V(G)=2（days 校验） ───

    @Test
    @DisplayName("班级活动 CL1：合法周期且已选班级 → 逐日活动 + 课程分布")
    void classroomReturnsClassActivity() {
        selectClass(CLASS);
        when(db.list(startsWith("WITH dates AS"), any(Object[].class))).thenReturn(List.of(
            Map.of("day", "2026-12-22", "registrations", 1L, "posts", 2L, "comments", 3L)));
        when(db.list(contains("GROUP BY course.name"), eq(CLASS)))
            .thenReturn(List.of(Map.of("course", "操作系统", "count", 5L)));

        Activity.ClassActivity result = activity.classroom(7);

        assertEquals(1, result.days().size());
        assertEquals(1L, result.days().get(0).registrations());
        assertEquals(2L, result.days().get(0).posts());
        assertEquals(3L, result.days().get(0).comments());
        assertEquals(1, result.courses().size());
        assertEquals("操作系统", result.courses().get(0).course());
        assertEquals(5L, result.courses().get(0).count());
    }

    @Test
    @DisplayName("班级活动 CL2：周期不是 7/14 → 400 VALIDATION_ERROR")
    void classroomRejectsUnsupportedDays() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> activity.classroom(5));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertEquals("仅支持查看最近 7 或 14 天", problem.getMessage());
        verifyNoInteractions(db);
    }

    // ─── 学习历史明细 Preferences.history：V(G)=3（page 下限 / 上限） ───

    @Test
    @DisplayName("学习历史 H1：合法页码 → 返回复述/自习/复习/发帖四类统一记录")
    void historyReturnsUnifiedRecords() {
        when(db.list(contains("UNION ALL"), eq(LEARNER), eq(LEARNER), eq(LEARNER), eq(LEARNER),
            isNull(), eq(0)))
            .thenReturn(List.of(Map.of("id", "r1", "kind", "recitation", "happened", "2026-12-22",
                "label", "HINT")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) preferences.history(1);

        assertEquals(1, result.size());
        assertEquals("recitation", result.get(0).get("kind"));
        assertEquals("HINT", result.get(0).get("label"));
        // 四类来源全部限定当前学生本人（owner 四次绑定）
        verify(db).list(contains("UNION ALL"), eq(LEARNER), eq(LEARNER), eq(LEARNER), eq(LEARNER),
            isNull(), eq(0));
    }

    @Test
    @DisplayName("学习历史 H2：页码 < 1 → 400 页码无效")
    void historyRejectsPageBelowOne() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> preferences.history(0));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertEquals("页码无效", problem.getMessage());
        verify(db, never()).list(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("学习历史 H3：页码 > 100000 → 400 页码无效")
    void historyRejectsPageAboveLimit() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> preferences.history(100_001));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertEquals("页码无效", problem.getMessage());
        verify(db, never()).list(anyString(), any(Object[].class));
    }

    // ─── 数据导出 Preferences.export：V(G)=2（是否有复述记录） ───

    @Test
    @DisplayName("导出 E1：无复述记录 → 跳过自评补全，返回空 recitations")
    void exportSkipsAssessmentWhenNoRecitations() {
        when(db.list(startsWith("SELECT id,body AS text"), eq(LEARNER))).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) preferences.export();

        assertTrue(((List<?>) result.get("recitations")).isEmpty());
        verify(db, never()).list(contains("FROM self_assessment"), any(Object[].class));
    }

    @Test
    @DisplayName("导出 E2：存在复述记录 → 查询自评并逐条挂载 ratings")
    void exportAttachesRatingsWhenRecitationsExist() {
        Map<String, Object> recitation = new LinkedHashMap<>();
        recitation.put("id", "recitation-1");
        recitation.put("challengeSealed", Boolean.TRUE);
        when(db.list(startsWith("SELECT id,body AS text"), eq(LEARNER))).thenReturn(List.of(recitation));
        when(db.booleans(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(db.list(contains("FROM self_assessment"), any(Object[].class)))
            .thenReturn(List.of(Map.of("recitation_id", "recitation-1", "result", "MASTERED")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) preferences.export();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recitations = (List<Map<String, Object>>) result.get("recitations");
        assertEquals(1, recitations.size());
        assertEquals(List.of("MASTERED"), recitations.get(0).get("ratings"));
        verify(db).list(contains("FROM self_assessment"), any(Object[].class));
    }

    @Test
    @DisplayName("导出 E3：仅含本人学习数据段，绝不触碰其他用户数据/密钥/会话凭据")
    void exportContainsOnlyOwnLearningData() {
        when(db.list(startsWith("SELECT id,body AS text"), eq(LEARNER))).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) preferences.export();

        // 导出结构只包含 12 个本人学习数据段，不含会话 / 密钥 / 密码等字段
        assertEquals(Set.of("chapters", "reviewHistory", "posts", "settings", "plan", "recitations",
                "studies", "reviews", "keywords", "courses", "notes", "cards"),
            result.keySet());
        // 绝不查询会话表、密钥表或含密码的字段
        verify(db, never()).list(contains("auth_session"), any(Object[].class));
        verify(db, never()).list(contains("api_key"), any(Object[].class));
        verify(db, never()).list(contains("password"), any(Object[].class));
        // 学习数据均以当前学生 owner/user 为作用域
        verify(db, atLeastOnce()).list(contains("owner_id=?"), eq(LEARNER));
        verify(db, atLeastOnce()).list(contains("user_id=?"), eq(LEARNER));
        verify(db).find(contains("WHERE owner_id=?"), eq(LEARNER));
    }
}
