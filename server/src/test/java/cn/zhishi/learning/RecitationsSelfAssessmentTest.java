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
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 知识点自评模块 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>覆盖 {@link Recitations} 的逐知识点自评保存 {@code saveAssessments}、自评校验
 * {@code assessmentChoices} 与最终提交 {@code complete}，验证以下契约：
 * <ol>
 *   <li>学生对本次复述涉及的每个知识点分别评价（逐知识点写入 {@code self_assessment}）；</li>
 *   <li>自评结果仅限 {@code MASTERED / UNSURE / MISSED}；</li>
 *   <li>只有学生最终提交的自评结果用于掌握情况判断（完成时写入 {@code self_assessment} 并据此排程）；</li>
 *   <li>AI 预评结果只作为建议存放在 {@code ai_result}，不覆盖学生最终选择；</li>
 *   <li>复述完成前必须提交全部知识点自评，否则拒绝完成；</li>
 *   <li>最终提交在同一事务内保存评估、完成状态与复习排程（{@link Reviews#apply}）。</li>
 * </ol>
 *
 * <p>复习排程 {@link Reviews#nextSchedule} 的细分由 {@link ReviewsScheduleTest} 覆盖，这里只校验
 * {@code complete} 以学生最终评分为参数调用 {@link Reviews#apply}。完成流程的其余生命周期分支
 * （幂等、修订、可读、正文、无知识点等）见 {@link RecitationsChallengeTest}。
 *
 * <p>约定：每个「校验点」（会改变控制流的 {@code if} 或会抛异常的校验调用）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}。
 *
 * <pre>
 * 方法                 V(G)  独立路径               测试用例
 * assessmentChoices     10  A1..A10               resultsAllowOnlyThreeStates、choicesRejectsNonList、
 *                                                 choicesRejectsTooManyItems、choicesAcceptsEmptyList、
 *                                                 choicesRejectsNonMapEntry、choicesRejectsNonStringPoint、
 *                                                 choicesRejectsNonStringResult、choicesRejectsUnknownResult、
 *                                                 choicesRejectsForeignPoint、choicesRejectsDuplicatePoint、
 *                                                 choicesKeepsSubmittedOrder
 * saveAssessments       10  SA1..SA10             saveRejectsCompleted、saveRejectsStaleRevision、
 *                                                 saveRejectsBeforeAssessment、saveRejectsBlankBody、
 *                                                 saveRejectsInaccessibleMaterial、saveRejectsInvalidResult、
 *                                                 saveRejectsDuplicatePoint、saveEnhancedWritesAndBumpsRevision、
 *                                                 saveLegacyStartsAssessment、saveLegacyKeepsTimestampWhenStarted
 * complete(自评切片)     5  C1..C5                 completeSavesAssessmentCompletionAndSchedule、
 *                                                 completeRejectsIncompleteAssessment、completeIgnoresAiSuggestion、
 *                                                 completeLegacyRatingsRequireAllPoints、completeLegacyRejectsPartialRatings
 * </pre>
 */
class RecitationsSelfAssessmentTest {
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String RECITATION = "33333333-3333-4333-8333-333333333333";
    private static final String REVIEW = "44444444-4444-4444-8444-444444444444";
    private static final String FLOW = Recitations.F3_FLOW;

    private static final String APP_USER_LOCK = "SELECT id FROM app_user WHERE id=? FOR UPDATE";
    private static final String LOCK = "SELECT * FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE FOR UPDATE";

    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = mock(Reviews.class);
    private final ExpressionAnalysis analysis = mock(ExpressionAnalysis.class);
    private final ClassScope scope = mock(ClassScope.class);

    /** 生命周期用例：重写 detail，避免为断言写库副作用而堆砌详情查询。 */
    private final Recitations recitations = new Recitations(db, materials, reviews, analysis, scope) {
        @Override public Map<String, Object> detail(String id) { return Map.of("id", id); }
    };

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 自评校验 assessmentChoices：V(G)=10（列表/数量/条目类型/知识点/结果/枚举/归属/重复） ───

    @Test
    @DisplayName("自评结果集：仅 MASTERED / UNSURE / MISSED 三种状态")
    void resultsAllowOnlyThreeStates() {
        assertEquals(Set.of("MASTERED", "MISSED", "UNSURE"), Recitations.RESULTS);
    }

    @Test
    @DisplayName("校验 A1：items 不是列表 → 400 VALIDATION_ERROR")
    void choicesRejectsNonList() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> Recitations.assessmentChoices(threePoints(), "not-a-list"));
        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
    }

    @Test
    @DisplayName("校验 A2：items 超过 100 个 → 400 VALIDATION_ERROR")
    void choicesRejectsTooManyItems() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> Recitations.assessmentChoices(
            threePoints(), java.util.Collections.nCopies(101, Map.of("knowledgePointId", "p1", "result", "MASTERED"))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A3：空列表 → 返回空结果（无知识点自评）")
    void choicesAcceptsEmptyList() {
        assertTrue(Recitations.assessmentChoices(threePoints(), List.of()).isEmpty());
    }

    @Test
    @DisplayName("校验 A4：条目不是对象 → 400 VALIDATION_ERROR")
    void choicesRejectsNonMapEntry() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> Recitations.assessmentChoices(threePoints(), List.of("a-string-entry")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A5：knowledgePointId 不是文本 → 400 VALIDATION_ERROR")
    void choicesRejectsNonStringPoint() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> Recitations.assessmentChoices(threePoints(), List.of(Map.of("knowledgePointId", 123, "result", "MASTERED"))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A6：result 不是文本 → 400 VALIDATION_ERROR")
    void choicesRejectsNonStringResult() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> Recitations.assessmentChoices(threePoints(), List.of(Map.of("knowledgePointId", "p1", "result", 1))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A7：result 不在 MASTERED/UNSURE/MISSED 内 → 400 VALIDATION_ERROR")
    void choicesRejectsUnknownResult() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> Recitations.assessmentChoices(threePoints(), List.of(Map.of("knowledgePointId", "p1", "result", "EXCELLENT"))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A8：知识点不属于当前版本 → 400 VALIDATION_ERROR")
    void choicesRejectsForeignPoint() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> Recitations.assessmentChoices(threePoints(), List.of(Map.of("knowledgePointId", "p-foreign", "result", "MASTERED"))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A9：同一知识点重复提交 → 400 VALIDATION_ERROR")
    void choicesRejectsDuplicatePoint() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> Recitations.assessmentChoices(
            threePoints(), List.of(
                Map.of("knowledgePointId", "p1", "result", "MASTERED"),
                Map.of("knowledgePointId", "p1", "result", "UNSURE"))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("校验 A10：三个知识点分别评价三种状态 → 按提交顺序返回映射")
    void choicesKeepsSubmittedOrder() {
        Map<String, String> result = Recitations.assessmentChoices(threePoints(), List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE"),
            Map.of("knowledgePointId", "p3", "result", "MISSED")));

        assertEquals(List.of("p1", "p2", "p3"), new ArrayList<>(result.keySet()));
        assertEquals("MASTERED", result.get("p1"));
        assertEquals("UNSURE", result.get("p2"));
        assertEquals("MISSED", result.get("p3"));
    }

    // ─── 保存自评 saveAssessments：V(G)=10（状态/修订/已进入自评/正文/可读/条目/分支返回） ───

    @Test
    @DisplayName("保存 SA1：复述已完成 → 409 REVISION_CONFLICT")
    void saveRejectsCompleted() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "COMPLETED", true, 1));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.saveAssessments(RECITATION, Map.of("items", List.of())));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("保存 SA2：修订号不一致 → 409 REVISION_CONFLICT")
    void saveRejectsStaleRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", true, 2));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.saveAssessments(RECITATION, Map.of(
            "revision", 1, "items", List.of(Map.of("knowledgePointId", "p1", "result", "MASTERED")))));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
    }

    @Test
    @DisplayName("保存 SA3：enhanced 未进入自评 → 409 CONFLICT")
    void saveRejectsBeforeAssessment() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", false, 1));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.saveAssessments(RECITATION, Map.of(
            "revision", 1, "items", List.of(Map.of("knowledgePointId", "p1", "result", "MASTERED")))));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
    }

    @Test
    @DisplayName("保存 SA4：旧版复述正文为空 → 400 VALIDATION_ERROR")
    void saveRejectsBlankBody() {
        login("learner", "STUDENT");
        Map<String, Object> row = recitationRow(null, "DRAFT", false, 1);
        row.put("body", "");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(row);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.saveAssessments(RECITATION, Map.of("items", List.of())));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
    }

    @Test
    @DisplayName("保存 SA5：材料不可读 → 404")
    void saveRejectsInaccessibleMaterial() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.saveAssessments(RECITATION, Map.of(
            "revision", 1, "items", List.of(Map.of("knowledgePointId", "p1", "result", "MASTERED")))));

        assertEquals(404, problem.status);
    }

    @Test
    @DisplayName("保存 SA6：结果不在三种状态内 → 400 VALIDATION_ERROR")
    void saveRejectsInvalidResult() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.saveAssessments(RECITATION, Map.of(
            "revision", 1, "items", List.of(Map.of("knowledgePointId", "p1", "result", "EXCELLENT")))));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("保存 SA7：同一知识点重复提交 → 400 VALIDATION_ERROR")
    void saveRejectsDuplicatePoint() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.saveAssessments(RECITATION, Map.of(
            "revision", 1, "items", List.of(
                Map.of("knowledgePointId", "p1", "result", "MASTERED"),
                Map.of("knowledgePointId", "p1", "result", "UNSURE")))));

        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("保存 SA8：enhanced 成功 → 逐知识点写入并返回 revision+1")
    void saveEnhancedWritesAndBumpsRevision() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION))).thenReturn(List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) recitations.saveAssessments(RECITATION, Map.of(
            "revision", 1, "items", List.of(
                Map.of("knowledgePointId", "p1", "result", "MASTERED"),
                Map.of("knowledgePointId", "p2", "result", "UNSURE"))));

        assertEquals(2, result.get("revision"));
        verify(db).run(eq("DELETE FROM self_assessment WHERE recitation_id=?"), eq(RECITATION));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("MASTERED"), eq("p1"));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("UNSURE"), eq("p2"));
        verify(db).run(sqlContaining("UPDATE recitation SET revision=revision+1"), eq(RECITATION));
    }

    @Test
    @DisplayName("保存 SA9：旧版首次自评 → 写入并置 assessment_started=TRUE")
    void saveLegacyStartsAssessment() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(null, "DRAFT", false, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION))).thenReturn(List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE")));

        recitations.saveAssessments(RECITATION, Map.of("items", List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE"))));

        verify(db).run(sqlContaining("UPDATE recitation SET assessment_started=TRUE", "revision=revision+1"), eq(RECITATION));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("MASTERED"), eq("p1"));
    }

    @Test
    @DisplayName("保存 SA10：旧版已自评再次保存 → 仅刷新 updated_at，不重开自评")
    void saveLegacyKeepsTimestampWhenStarted() {
        login("learner", "STUDENT");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(null, "DRAFT", true, 3));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION))).thenReturn(List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE")));

        recitations.saveAssessments(RECITATION, Map.of("items", List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE"))));

        verify(db).run(sqlContaining("UPDATE recitation SET updated_at=CURRENT_TIMESTAMP(3)"), eq(RECITATION));
        verify(db, never()).run(sqlContaining("assessment_started=TRUE"), any(Object[].class));
    }

    // ─── 完成 complete（自评切片）：最终提交 = 保存评估 + 完成状态 + 复习排程 ───

    @Test
    @DisplayName("完成 C1：最终提交同时保存逐知识点自评、完成状态与复习排程")
    void completeSavesAssessmentCompletionAndSchedule() {
        login("learner", "STUDENT");
        stubCompletePrereqs(recitationRow(FLOW, "DRAFT", true, 1));

        recitations.complete(RECITATION, Map.of("revision", 1, "items", List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE"))));

        // 自评逐知识点写入 self_assessment
        verify(db).run(eq("DELETE FROM self_assessment WHERE recitation_id=?"), eq(RECITATION));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("MASTERED"), eq("p1"));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("UNSURE"), eq("p2"));
        // 完成状态
        verify(db).run(sqlContaining("UPDATE recitation SET state='COMPLETED'"), any(), eq(RECITATION));
        // 复习排程基于学生最终提交结果
        verify(reviews).apply(eq(RECITATION), eq(REVIEW), argThat((List<Map<String, Object>> ratings) ->
            ratings.size() == 2
                && "p1".equals(ratings.get(0).get("knowledgePointId")) && "MASTERED".equals(ratings.get(0).get("result"))
                && "p2".equals(ratings.get(1).get("knowledgePointId")) && "UNSURE".equals(ratings.get(1).get("result"))));
    }

    @Test
    @DisplayName("完成 C2：未提交全部知识点自评 → 409 ASSESSMENT_INCOMPLETE")
    void completeRejectsIncompleteAssessment() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(FLOW, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.complete(RECITATION, Map.of(
            "revision", 1, "items", List.of(Map.of("knowledgePointId", "p1", "result", "MASTERED")))));

        assertEquals(409, problem.status);
        assertEquals("ASSESSMENT_INCOMPLETE", problem.code);
        verify(reviews, never()).apply(anyString(), any(), anyList());
    }

    @Test
    @DisplayName("完成 C3：AI 预评建议不覆盖学生最终选择")
    void completeIgnoresAiSuggestion() {
        login("learner", "STUDENT");
        Map<String, Object> row = recitationRow(FLOW, "DRAFT", true, 1);
        row.put("ai_result", "{\"preassessment\":{\"items\":["
            + "{\"knowledgePointId\":\"p1\",\"result\":\"MISSED\"},"
            + "{\"knowledgePointId\":\"p2\",\"result\":\"MISSED\"}]}}");
        stubCompletePrereqs(row);

        recitations.complete(RECITATION, Map.of("revision", 1, "items", List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE"))));

        // 学生最终选择被写入，而非 AI 建议的 MISSED
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("MASTERED"), eq("p1"));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("UNSURE"), eq("p2"));
        verify(reviews).apply(eq(RECITATION), eq(REVIEW), argThat((List<Map<String, Object>> ratings) ->
            ratings.size() == 2 && ratings.stream().noneMatch(r -> "MISSED".equals(r.get("result")))));
    }

    @Test
    @DisplayName("完成 C4：旧版 ratings 逐知识点提交全部结果后完成")
    void completeLegacyRatingsRequireAllPoints() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(null, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION))).thenReturn(List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "MISSED")));
        when(db.row(contains("GREATEST(CURRENT_TIMESTAMP"), eq("learner"), eq(VERSION)))
            .thenReturn(Map.of("completed", new Timestamp(1_700_000_000_000L)));

        recitations.complete(RECITATION, Map.of("ratings", List.of("MASTERED", "MISSED")));

        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("MASTERED"), eq("p1"));
        verify(db).run(sqlContaining("INSERT INTO self_assessment"), eq(RECITATION), eq("MISSED"), eq("p2"));
        verify(db).run(sqlContaining("UPDATE recitation SET state='COMPLETED'"), any(), eq(RECITATION));
        verify(reviews).apply(eq(RECITATION), eq(REVIEW), anyList());
    }

    @Test
    @DisplayName("完成 C5：旧版 ratings 数量不齐 → 409 ASSESSMENT_INCOMPLETE")
    void completeLegacyRejectsPartialRatings() {
        login("learner", "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(recitationRow(null, "DRAFT", true, 1));
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> recitations.complete(RECITATION, Map.of(
            "ratings", List.of("MASTERED"))));

        assertEquals(409, problem.status);
        assertEquals("ASSESSMENT_INCOMPLETE", problem.code);
        verify(reviews, never()).apply(anyString(), any(), anyList());
    }

    // ─── helpers ───

    private void stubCompletePrereqs(Map<String, Object> row) {
        when(db.row(eq(APP_USER_LOCK), eq("learner"))).thenReturn(Map.of("id", "learner"));
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(row);
        when(materials.accessible(VERSION)).thenReturn(true);
        when(materials.pointRows(VERSION)).thenReturn(points());
        when(db.list(contains("FROM self_assessment a"), eq(RECITATION))).thenReturn(List.of(
            Map.of("knowledgePointId", "p1", "result", "MASTERED"),
            Map.of("knowledgePointId", "p2", "result", "UNSURE")));
        when(db.row(contains("GREATEST(CURRENT_TIMESTAMP"), eq("learner"), eq(VERSION)))
            .thenReturn(Map.of("completed", new Timestamp(1_700_000_000_000L)));
    }

    private static List<Map<String, Object>> points() {
        return List.of(
            Map.of("id", "p1", "pointText", "点一"),
            Map.of("id", "p2", "pointText", "点二"));
    }

    private static List<Map<String, Object>> threePoints() {
        return List.of(
            Map.of("id", "p1", "pointText", "点一"),
            Map.of("id", "p2", "pointText", "点二"),
            Map.of("id", "p3", "pointText", "点三"));
    }

    private static Map<String, Object> recitationRow(String flow, String state, boolean started, int revision) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("f3_flow", flow);
        row.put("state", state);
        row.put("assessment_started", started);
        row.put("version_id", VERSION);
        row.put("revision", revision);
        row.put("body", "复述正文");
        row.put("supplement_body", null);
        row.put("ai_result", null);
        row.put("review_id", REVIEW);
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
