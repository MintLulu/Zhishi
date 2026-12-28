package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 复习中心模块 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>覆盖 {@link Reviews} 的复习任务展示 {@code list}/{@code view}、回忆练习入口 {@code reveal}、
 * 回忆提交 {@code recall}、复习周期/优先级设置 {@code preferences}、复习历史 {@code history}
 * 与草稿练习 {@code practiceDraft}，对应需求：
 * <ol>
 *   <li>复习中心用于展示<strong>即将到期、今天到期和逾期</strong>的学习计划及知识点复习安排；</li>
 *   <li>学生可以进入知识点回忆练习，<strong>查看内容并评价掌握程度</strong>（MASTERED / UNSURE / MISSED）；</li>
 *   <li>提交后系统<strong>记录复习结果</strong>，并根据<strong>复习曲线</strong>更新下一次复习日期。</li>
 * </ol>
 *
 * <p>复习曲线 {@link Reviews#nextSchedule} 的细分已由 {@link ReviewsScheduleTest} 覆盖；对比/首轮复述
 * 由 {@link ReviewFirstRoundsTest} 覆盖。本类从「回忆提交」入口重新校验曲线的三档结果（MISSED→次日、
 * UNSURE→隔天、MASTERED→进阶并延长间隔），并覆盖幂等重放与冲突。
 *
 * <p>约定：每个「判定节点」（会改变控制流走向、或会抛异常的校验点）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}。复合判定（{@code &&}/{@code ||}）拆为多个简单条件节点。
 *
 * <pre>
 * 模块                 V(G)  判定节点                          测试用例
 * view()                6   D1 materialState=ACTIVE / D2 知识点非空 /   listMarksOverduePendingAsDueNow、
 *                           D3 state=PENDING / D4 due 不晚于今天 /        listMarksDueTodayAsDueNow、
 *                           D5 intervals=null                            listKeepsUpcomingNotDueNow、
 *                                                                        listKeepsMasteredNotDueNow、
 *                                                                        listUnavailableWhenMaterialNotActive、
 *                                                                        listUnavailableWhenBlankPoint、
 *                                                                        listAppliesDefaultIntervals、
 *                                                                        listParsesCustomIntervals
 * reveal()/recallTask()  5   D1 任务归属 / D2 materialState≠ACTIVE /        revealReturnsRecallContent、
 *                           D3 不可读 / D4 知识点空白                       revealRejectsMissingReview、
 *                                                                        revealRejectsDeletedMaterial、
 *                                                                        revealRejectsInaccessibleMaterial、
 *                                                                        revealRejectsBlankPoint
 * recall()              9   D1 attemptId 格式 / D2 rating 枚举 /           recallMissedSchedulesNextDay、
 *                           D3 任务归属 / D4..D6 recallTask /              recallUnsureSchedulesTwoDays、
 *                           D7 是否已提交 / D8 幂等冲突                     recallMasteredAdvancesCurve、
 *                                                                        recallReplaysIdempotently、
 *                                                                        recallRejectsConflictingReplay、
 *                                                                        recallRejectsMalformedAttempt、
 *                                                                        recallRejectsInvalidRating、
 *                                                                        recallRejectsMissingReview、
 *                                                                        recallRejectsInaccessibleMaterial
 * preferences()         5   D1 任务归属 / D2 priority 枚举 /              preferencesUpdatesPriorityAndIntervals、
 *                           D3 intervals 列表合法 / D4 间隔天数合法         preferencesRejectsInvalidPriority、
 *                                                                        preferencesRejectsNonListIntervals、
 *                                                                        preferencesRejectsEmptyIntervals、
 *                                                                        preferencesRejectsTooManyIntervals、
 *                                                                        preferencesRejectsInvalidIntervalDay、
 *                                                                        preferencesRejectsMissingReview
 * history()             2   D1 任务归属                                   historyReturnsRecords、
 *                                                                        historyRejectsMissingReview
 * practiceDraft()       3   D1 任务归属 / D2 是否有草稿                    practiceDraftReturnsDraftId、
 *                                                                        practiceDraftReturnsEmptyWhenNoDraft、
 *                                                                        practiceDraftRejectsMissingReview
 * </pre>
 */
class ReviewsTest {
    private static final String LEARNER = "00000000-0000-0000-0000-000000000001";
    private static final String REVIEW = "44444444-4444-4444-8444-444444444444";
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String ATTEMPT = "55555555-5555-4555-8555-555555555555";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final String APP_USER_LOCK = "SELECT id FROM app_user WHERE id=? FOR UPDATE";
    private static final String HISTORY_FIND =
        "SELECT review_id,action,rating,due FROM review_history WHERE id=? FOR UPDATE";

    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = new Reviews(db, "Asia/Shanghai", new ExpressionAnalysis(), materials);

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private static LocalDate today() { return LocalDate.now(ZONE); }

    // ─── 复习中心展示 list / view：V(G)=6 ───

    @Test
    @DisplayName("展示 V1：逾期任务（PENDING + 到期日已过）→ available 且 dueNow")
    void listMarksOverduePendingAsDueNow() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "ACTIVE", "互斥", today().minusDays(2).toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        Map<String, Object> row = result.get(0);
        assertEquals(true, row.get("available"));
        assertEquals(true, row.get("dueNow"));
        assertEquals(List.of(1, 3, 7), row.get("intervals"));
        // 排序契约：按掌握状态、到期日、优先级排序
        verify(db).list(sqlContaining("ORDER BY r.state='MASTERED',r.due", "CASE r.priority WHEN 'HIGH'"), eq(LEARNER));
    }

    @Test
    @DisplayName("展示 V1b：今天到期（due == 今天）→ dueNow=true")
    void listMarksDueTodayAsDueNow() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "ACTIVE", "互斥", today().toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(true, result.get(0).get("available"));
        assertEquals(true, result.get(0).get("dueNow"));
    }

    @Test
    @DisplayName("展示 V2：即将到期（到期日在未来）→ available 但 dueNow=false")
    void listKeepsUpcomingNotDueNow() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "ACTIVE", "互斥", today().plusDays(3).toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(true, result.get(0).get("available"));
        assertEquals(false, result.get(0).get("dueNow"));
    }

    @Test
    @DisplayName("展示 V3：已掌握（MASTERED）即使到期日已过 → dueNow=false")
    void listKeepsMasteredNotDueNow() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "MASTERED", "ACTIVE", "互斥", today().minusDays(2).toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(true, result.get(0).get("available"));
        assertEquals(false, result.get(0).get("dueNow"));
    }

    @Test
    @DisplayName("展示 V4：材料非 ACTIVE → available=false 且 dueNow=false")
    void listUnavailableWhenMaterialNotActive() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "DELETED", "互斥", today().minusDays(2).toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(false, result.get(0).get("available"));
        assertEquals(false, result.get(0).get("dueNow"));
    }

    @Test
    @DisplayName("展示 V5：知识点为空 → available=false")
    void listUnavailableWhenBlankPoint() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "ACTIVE", "", today().minusDays(2).toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(false, result.get(0).get("available"));
        assertEquals(false, result.get(0).get("dueNow"));
    }

    @Test
    @DisplayName("展示 V6：intervals 为空 → 采用默认复习周期 [1,3,7]")
    void listAppliesDefaultIntervals() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "ACTIVE", "互斥", today().minusDays(2).toString(), null)));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(List.of(1, 3, 7), result.get(0).get("intervals"));
        verify(db, never()).listJson(any());
    }

    @Test
    @DisplayName("展示 V7：intervals 为 JSON 文本 → 解析为自定义复习周期")
    void listParsesCustomIntervals() {
        login(LEARNER, "STUDENT");
        when(db.list(sqlContaining("WHERE r.owner_id=?"), eq(LEARNER))).thenReturn(List.of(
            reviewRow("r1", "PENDING", "ACTIVE", "互斥", today().minusDays(2).toString(), "[1,7,30]")));
        when(db.listJson("[1,7,30]")).thenReturn(List.of("1", "7", "30"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.list();

        assertEquals(List.of(1, 7, 30), result.get(0).get("intervals"));
        verify(db).listJson("[1,7,30]");
    }

    // ─── 进入回忆练习查看内容 reveal / recallTask：V(G)=4 ───

    @Test
    @DisplayName("回忆练习 R1：材料可读且知识点非空 → 返回 point/version/title")
    void revealReturnsRecallContent() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(materials.accessible(VERSION)).thenReturn(true);

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reviews.reveal(REVIEW);

        assertEquals("互斥", result.get("point"));
        assertEquals(1, result.get("version"));
        assertEquals("操作系统", result.get("title"));
    }

    @Test
    @DisplayName("回忆练习 R2：任务不存在/不属于本人 → 404")
    void revealRejectsMissingReview() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenThrow(cn.zhishi.core.Api.missing());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.reveal(REVIEW));

        assertEquals(404, problem.status);
        assertEquals("RESOURCE_NOT_FOUND", problem.code);
        verify(materials, never()).accessible(anyString());
    }

    @Test
    @DisplayName("回忆练习 R3：材料已删除 → 404（短路，不再校验可读性）")
    void revealRejectsDeletedMaterial() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("DELETED", "互斥", VERSION, 1, "操作系统"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.reveal(REVIEW));

        assertEquals(404, problem.status);
        assertEquals("RESOURCE_NOT_FOUND", problem.code);
        verify(materials, never()).accessible(anyString());
    }

    @Test
    @DisplayName("回忆练习 R4：材料不可读 → 404")
    void revealRejectsInaccessibleMaterial() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.reveal(REVIEW));

        assertEquals(404, problem.status);
    }

    @Test
    @DisplayName("回忆练习 R5：知识点为空 → 404")
    void revealRejectsBlankPoint() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "", VERSION, 1, "操作系统"));
        when(materials.accessible(VERSION)).thenReturn(true);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.reveal(REVIEW));

        assertEquals(404, problem.status);
    }

    // ─── 回忆提交 recall：V(G)=9 ───

    @Test
    @DisplayName("回忆提交 RC1：MISSED → 记录结果并按复习曲线次日到期（stage 0）")
    void recallMissedSchedulesNextDay() {
        login(LEARNER, "STUDENT");
        stubRecallPrereqs(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.find(eq(HISTORY_FIND), eq(ATTEMPT))).thenReturn(Optional.empty());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reviews.recall(REVIEW,
            Map.of("attemptId", ATTEMPT, "rating", "MISSED"));

        assertEquals("MISSED", result.get("rating"));
        assertEquals(today().plusDays(1), result.get("due"));
        verify(db).run(sqlContaining("UPDATE reviews SET rating=?,state='PENDING',stage=?,due=?"),
            eq("MISSED"), eq(0), eq(today().plusDays(1)), eq(REVIEW));
        verify(db).run(sqlContaining("INSERT INTO review_history", "'RECALL'"),
            eq(ATTEMPT), eq(REVIEW), eq("MISSED"), eq(today().plusDays(1)));
    }

    @Test
    @DisplayName("回忆提交 RC2：UNSURE → 隔天到期（stage 0）")
    void recallUnsureSchedulesTwoDays() {
        login(LEARNER, "STUDENT");
        stubRecallPrereqs(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.find(eq(HISTORY_FIND), eq(ATTEMPT))).thenReturn(Optional.empty());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reviews.recall(REVIEW,
            Map.of("attemptId", ATTEMPT, "rating", "UNSURE"));

        assertEquals("UNSURE", result.get("rating"));
        assertEquals(today().plusDays(2), result.get("due"));
        verify(db).run(sqlContaining("UPDATE reviews SET rating=?,state='PENDING',stage=?,due=?"),
            eq("UNSURE"), eq(0), eq(today().plusDays(2)), eq(REVIEW));
    }

    @Test
    @DisplayName("回忆提交 RC3：MASTERED → 沿复习曲线进阶 stage+1 并延长间隔")
    void recallMasteredAdvancesCurve() {
        login(LEARNER, "STUDENT");
        stubRecallPrereqs(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.find(eq(HISTORY_FIND), eq(ATTEMPT))).thenReturn(Optional.empty());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reviews.recall(REVIEW,
            Map.of("attemptId", ATTEMPT, "rating", "MASTERED"));

        assertEquals("MASTERED", result.get("rating"));
        assertEquals(today().plusDays(3), result.get("due")); // stage 0→1，days[1]=3
        verify(db).run(sqlContaining("UPDATE reviews SET rating=?,state='PENDING',stage=?,due=?"),
            eq("MASTERED"), eq(1), eq(today().plusDays(3)), eq(REVIEW));
    }

    @Test
    @DisplayName("回忆提交 RC4：相同 attempt 幂等重放 → 返回原到期日，不重复写库")
    void recallReplaysIdempotently() {
        login(LEARNER, "STUDENT");
        stubRecallPrereqs(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        LocalDate due = today().plusDays(1);
        when(db.find(eq(HISTORY_FIND), eq(ATTEMPT))).thenReturn(Optional.of(
            Map.of("review_id", REVIEW, "action", "RECALL", "rating", "MISSED", "due", due)));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reviews.recall(REVIEW,
            Map.of("attemptId", ATTEMPT, "rating", "MISSED"));

        assertEquals("MISSED", result.get("rating"));
        assertEquals(due, result.get("due"));
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("回忆提交 RC5：attempt 已用于不同评价 → 409 CONFLICT")
    void recallRejectsConflictingReplay() {
        login(LEARNER, "STUDENT");
        stubRecallPrereqs(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.find(eq(HISTORY_FIND), eq(ATTEMPT))).thenReturn(Optional.of(
            Map.of("review_id", REVIEW, "action", "RECALL", "rating", "MASTERED")));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> reviews.recall(REVIEW, Map.of("attemptId", ATTEMPT, "rating", "MISSED")));

        assertEquals(409, problem.status);
        assertEquals("CONFLICT", problem.code);
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("回忆提交 RC6：attemptId 非法 → 400 VALIDATION_ERROR")
    void recallRejectsMalformedAttempt() {
        login(LEARNER, "STUDENT");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> reviews.recall(REVIEW, Map.of("attemptId", "not-a-uuid", "rating", "MISSED")));

        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertEquals("attemptId 格式无效", problem.getMessage());
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("回忆提交 RC7：rating 非法 → 400 VALIDATION_ERROR")
    void recallRejectsInvalidRating() {
        login(LEARNER, "STUDENT");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> reviews.recall(REVIEW, Map.of("attemptId", ATTEMPT, "rating", "EXCELLENT")));

        assertEquals(400, problem.status);
        assertEquals("rating 无效", problem.getMessage());
        verifyNoInteractions(db);
    }

    @Test
    @DisplayName("回忆提交 RC8：任务不存在/不属于本人 → 404（先锁定用户再校验任务）")
    void recallRejectsMissingReview() {
        login(LEARNER, "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq(LEARNER))).thenReturn(Map.of("id", LEARNER));
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenThrow(cn.zhishi.core.Api.missing());

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> reviews.recall(REVIEW, Map.of("attemptId", ATTEMPT, "rating", "MISSED")));

        assertEquals(404, problem.status);
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("回忆提交 RC9：材料不可读 → 404（先锁定用户再校验任务）")
    void recallRejectsInaccessibleMaterial() {
        login(LEARNER, "STUDENT");
        when(db.row(eq(APP_USER_LOCK), eq(LEARNER))).thenReturn(Map.of("id", LEARNER));
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> reviews.recall(REVIEW, Map.of("attemptId", ATTEMPT, "rating", "MISSED")));

        assertEquals(404, problem.status);
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    // ─── 复习周期/优先级设置 preferences：V(G)=5 ───

    @Test
    @DisplayName("复习偏好 P1：设置优先级与复习周期 → 写入并返回视图")
    void preferencesUpdatesPriorityAndIntervals() {
        login(LEARNER, "STUDENT");
        doReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"))
            .when(db).row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER));
        doReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"))
            .when(db).row(checkNoLockSql(), eq(REVIEW), eq(LEARNER));
        when(db.json(List.of(1, 7, 30))).thenReturn("[1,7,30]");

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", List.of(1, 7, 30)));

        verify(db).json(List.of(1, 7, 30));
        verify(db).run(sqlContaining("UPDATE reviews SET priority=?,intervals=?,stage=LEAST(stage,?)"),
            eq("HIGH"), eq("[1,7,30]"), eq(2), eq(REVIEW));
        assertEquals(true, result.get("available"));
        assertEquals(true, result.get("dueNow")); // PENDING 且到期日已过
    }

    @Test
    @DisplayName("复习偏好 P2：priority 非法 → 400 VALIDATION_ERROR")
    void preferencesRejectsInvalidPriority() {
        login(LEARNER, "STUDENT");
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "URGENT", "intervals", List.of(1, 7, 30))));

        assertEquals(400, problem.status);
        assertEquals("priority 无效", problem.getMessage());
        verify(db, never()).run(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("复习偏好 P3：intervals 非列表 → 400 VALIDATION_ERROR")
    void preferencesRejectsNonListIntervals() {
        login(LEARNER, "STUDENT");
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", "1,7,30")));

        assertEquals(400, problem.status);
        assertEquals("复习周期应包含 1—12 个间隔", problem.getMessage());
    }

    @Test
    @DisplayName("复习偏好 P4：intervals 为空 → 400 VALIDATION_ERROR")
    void preferencesRejectsEmptyIntervals() {
        login(LEARNER, "STUDENT");
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", List.of())));

        assertEquals(400, problem.status);
        assertEquals("复习周期应包含 1—12 个间隔", problem.getMessage());
    }

    @Test
    @DisplayName("复习偏好 P5：intervals 超过 12 个 → 400 VALIDATION_ERROR")
    void preferencesRejectsTooManyIntervals() {
        login(LEARNER, "STUDENT");
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals",
                java.util.Collections.nCopies(13, 1))));

        assertEquals(400, problem.status);
        assertEquals("复习周期应包含 1—12 个间隔", problem.getMessage());
    }

    @Test
    @DisplayName("复习偏好 P6：间隔天数非法（0 / 366 / 非整数）→ 400 VALIDATION_ERROR")
    void preferencesRejectsInvalidIntervalDay() {
        login(LEARNER, "STUDENT");
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));

        ApiProblem zero = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", List.of(0))));
        ApiProblem tooBig = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", List.of(366))));
        ApiProblem nonInt = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", List.of("1"))));

        for (ApiProblem problem : List.of(zero, tooBig, nonInt)) {
            assertEquals(400, problem.status);
            assertEquals("每个间隔应为 1—365 天", problem.getMessage());
        }
    }

    @Test
    @DisplayName("复习偏好 P7：任务不属于本人 → 404")
    void preferencesRejectsMissingReview() {
        login(LEARNER, "STUDENT");
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER)))
            .thenThrow(cn.zhishi.core.Api.missing());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.preferences(REVIEW,
            Map.of("priority", "HIGH", "intervals", List.of(1, 7, 30))));

        assertEquals(404, problem.status);
    }

    // ─── 复习历史 history：V(G)=2 ───

    @Test
    @DisplayName("复习历史 H1：返回本人该任务的历史记录")
    void historyReturnsRecords() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.list(sqlContaining("FROM review_history h LEFT JOIN recitation r", "WHERE h.review_id=?"),
            eq(LEARNER), eq(REVIEW)))
            .thenReturn(List.of(Map.of("action", "RECALL", "rating", "MISSED", "due", "2026-01-02")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) reviews.history(REVIEW);

        assertEquals(1, result.size());
        assertEquals("RECALL", result.get(0).get("action"));
        assertEquals("MISSED", result.get(0).get("rating"));
    }

    @Test
    @DisplayName("复习历史 H2：任务不属于本人 → 404")
    void historyRejectsMissingReview() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenThrow(cn.zhishi.core.Api.missing());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.history(REVIEW));

        assertEquals(404, problem.status);
    }

    // ─── 草稿练习 practiceDraft：V(G)=3 ───

    @Test
    @DisplayName("草稿练习 PD1：存在草稿 → 返回草稿 id")
    void practiceDraftReturnsDraftId() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.find(sqlContaining("FROM recitation", "WHERE review_id=? AND user_id=?"), eq(REVIEW), eq(LEARNER)))
            .thenReturn(Optional.of(Map.of("id", "recitation-1", "text", "草稿正文")));

        Map<String, String> result = reviews.practiceDraft(REVIEW);

        assertEquals(Map.of("id", "recitation-1"), result);
    }

    @Test
    @DisplayName("草稿练习 PD2：无草稿 → 返回空对象")
    void practiceDraftReturnsEmptyWhenNoDraft() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenReturn(taskRow("ACTIVE", "互斥", VERSION, 1, "操作系统"));
        when(db.find(sqlContaining("FROM recitation", "WHERE review_id=? AND user_id=?"), eq(REVIEW), eq(LEARNER)))
            .thenReturn(Optional.empty());

        Map<String, String> result = reviews.practiceDraft(REVIEW);

        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("草稿练习 PD3：任务不属于本人 → 404")
    void practiceDraftRejectsMissingReview() {
        login(LEARNER, "STUDENT");
        when(db.row(checkNoLockSql(), eq(REVIEW), eq(LEARNER)))
            .thenThrow(cn.zhishi.core.Api.missing());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> reviews.practiceDraft(REVIEW));

        assertEquals(404, problem.status);
    }

    // ─── helpers ───

    /** 回忆提交的前置：锁定用户 + 可读任务（未提交过该 attempt）。 */
    private void stubRecallPrereqs(Map<String, Object> task) {
        when(db.row(eq(APP_USER_LOCK), eq(LEARNER))).thenReturn(Map.of("id", LEARNER));
        when(db.row(checkForUpdateSql(), eq(REVIEW), eq(LEARNER))).thenReturn(task);
        when(materials.accessible(VERSION)).thenReturn(true);
    }

    private static Map<String, Object> reviewRow(String id, String state, String materialState,
                                                 String point, String due, Object intervals) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("state", state);
        row.put("materialState", materialState);
        row.put("point", point);
        row.put("due", due);
        row.put("intervals", intervals);
        return row;
    }

    private static Map<String, Object> taskRow(String materialState, String point, String versionId,
                                               int version, String title) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", REVIEW);
        row.put("materialState", materialState);
        row.put("point", point);
        row.put("versionId", versionId);
        row.put("version", version);
        row.put("title", title);
        row.put("intervals", null);
        row.put("stage", 0);
        row.put("state", "PENDING");
        row.put("due", "2000-01-01");
        row.put("rating", "MISSED");
        return row;
    }

    private static String checkForUpdateSql() {
        return argThat(sql -> sql.contains("FROM reviews r JOIN knowledge_point kp")
            && sql.contains("WHERE r.id=? AND r.owner_id=? FOR UPDATE"));
    }

    private static String checkNoLockSql() {
        return argThat(sql -> sql.contains("FROM reviews r JOIN knowledge_point kp")
            && sql.contains("WHERE r.id=? AND r.owner_id=?")
            && !sql.contains("FOR UPDATE"));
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
