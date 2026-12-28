package cn.zhishi.study;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.account.Tokens;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 自习专注模块 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>被测类 {@link Studies} 承载「自习专注」需求：学生选择倒计时 / 正计时 / 番茄钟三种计时模式并设置
 * 学习目标（{@code create}）；计时过程中通过事件流（{@code event}）驱动 TICK / PAUSE / INTERRUPT / RESUME /
 * END 状态机——普通模式依靠租约（lease）续租心跳维持计时、标签页后台或全屏中断时以 INTERRUPT 暂停；
 * 结束后（{@code summary}）补写总结，发布学习成果受 {@code eligibility} 门槛约束；删除（{@code delete}）
 * 同时撤回已发布成果。
 *
 * <p>约定：每个「校验点」（会改变控制流的 {@code if} 或会抛异常的校验调用，如 {@code identifier}/
 * {@code choice}/{@code integer}/{@code str}/{@code conflict}）计为一个判定节点，故 {@code V(G) = 判定节点数 + 1}。
 *
 * <pre>
 * 方法        V(G)  独立路径            测试用例
 * create       15  C1..C15             createDefaultsToCountdown、createStopwatchMode、createPomodoroMode、
 *                                      createRejectsInvalidGoal、createRejectsInvalidMode、createRejectsInvalidTimerKind、
 *                                      createRejectsInvalidBreakMinutes、createRejectsInvalidRounds、
 *                                      createRejectsOverlongPlan、createRejectsInvalidMaterialId、createRejectsInvalidTaskId、
 *                                      createReopensExistingIdempotently、createRejectsChangedRequestNumber、
 *                                      createRejectsWhenActiveStudyExists、createValidatesMaterialAndTask
 * event        29  E1..E29             重放·transformedTick·digest 命中·重放冲突·digest 冲突、
 *                                      gap·ended·tick·resume·pause·interrupt·end（见各 @DisplayName）
 * summary       3  S1..S3              summaryRejectsBeforeEnd、summarySavesAndStaysEligible、summaryRetractsWhenIneligible
 * delete        2  D1..D2              deleteRetractsStudy、deleteIsIdempotentWhenDeleted
 * shareReason   6  R1..R7              shareReason*（eligible / 未结束 / 无时长 / 时长不足 / 无总结 / 总结过短）
 * detail/view   3  V1..V3              detailReturnsView、viewRecomputesInterrupted、viewReportsBreak
 * list          1  L1                  listReturnsView
 * </pre>
 */
class StudiesTest {
    private static final String UID = "00000000-0000-0000-0000-000000000001";
    private static final String STUDY = "11111111-1111-4111-8111-111111111111";
    private static final String MATERIAL = "22222222-2222-4222-8222-222222222222";
    private static final String TASK = "33333333-3333-4333-8333-333333333333";
    private static final long LEASE = 6000L;
    private static final int MIN_SECONDS = 60;
    private static final int MIN_SUMMARY = 5;
    private static final String APP_USER_LOCK = "SELECT id FROM app_user WHERE id=? FOR UPDATE";
    private static final String EVENT_JSON = "[]";
    private static final String FINGERPRINT = Tokens.sha256(EVENT_JSON);

    private final Store db = mock(Store.class);

    /** 状态机用例：重写 detail，避免为断言写库副作用而堆砌详情查询。 */
    private final Studies studies = new Studies(db, LEASE, MIN_SECONDS, MIN_SUMMARY) {
        @Override public Map<String, Object> detail(String id) { return Map.of("id", id); }
    };

    /** 视图 / 详情 / 列表 / 分享资格用例：保留真实 detail 以观察 view 变换。 */
    private final Studies raw = new Studies(db, LEASE, MIN_SECONDS, MIN_SUMMARY);

    @BeforeEach void stubJson() { when(db.json(any())).thenReturn(EVENT_JSON); }

    @BeforeEach void login() { login(UID, "STUDENT"); }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    // ─── 创建 create：V(G)=14（id/mode/goal/timerKind/break/rounds/时长上限/material/task/幂等/活跃冲突） ───

    @Test
    @DisplayName("创建 C1：缺省 timerKind → 倒计时 COUNTDOWN，rounds=1、breaks=0")
    void createDefaultsToCountdown() {
        stubCreatePrereqs();

        Map<String, Object> result = (Map<String, Object>) studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10));

        assertEquals(STUDY, result.get("id"));
        verifyInsert("NORMAL", "COUNTDOWN", 0, 1);
    }

    @Test
    @DisplayName("创建 C2：正计时 STOPWATCH")
    void createStopwatchMode() {
        stubCreatePrereqs();

        studies.create(Map.of("id", STUDY, "mode", "NORMAL", "goal", 30, "timerKind", "STOPWATCH"));

        verifyInsert("NORMAL", "STOPWATCH", 0, 1);
    }

    @Test
    @DisplayName("创建 C3：番茄钟 POMODORO 携带休息时长与轮次")
    void createPomodoroMode() {
        stubCreatePrereqs();

        studies.create(Map.of("id", STUDY, "mode", "FOCUS", "goal", 25,
            "timerKind", "POMODORO", "breakMinutes", 5, "rounds", 4));

        verifyInsert("FOCUS", "POMODORO", 5, 4);
    }

    @Test
    @DisplayName("创建 C4：goal 越界（0 或 241）→ 400")
    void createRejectsInvalidGoal() {
        assertThrows(ApiProblem.class, () -> studies.create(Map.of("id", STUDY, "mode", "NORMAL", "goal", 0)));
        ApiProblem over = assertThrows(ApiProblem.class,
            () -> studies.create(Map.of("id", STUDY, "mode", "NORMAL", "goal", 241)));
        assertEquals(400, over.status);
        verify(db, never()).run(startsWith("INSERT INTO studies"), any(Object[].class));
    }

    @Test
    @DisplayName("创建 C5：mode 不在 NORMAL/FOCUS → 400")
    void createRejectsInvalidMode() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> studies.create(Map.of("id", STUDY, "mode", "TURBO", "goal", 10)));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("创建 C6：timerKind 非法 → 400")
    void createRejectsInvalidTimerKind() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10, "timerKind", "INVALID")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("创建 C7：番茄钟 breakMinutes 越界（0 或 61）→ 400")
    void createRejectsInvalidBreakMinutes() {
        assertThrows(ApiProblem.class, () -> studies.create(Map.of("id", STUDY, "mode", "FOCUS", "goal", 25,
            "timerKind", "POMODORO", "breakMinutes", 0, "rounds", 2)));
        assertThrows(ApiProblem.class, () -> studies.create(Map.of("id", STUDY, "mode", "FOCUS", "goal", 25,
            "timerKind", "POMODORO", "breakMinutes", 61, "rounds", 2)));
    }

    @Test
    @DisplayName("创建 C8：番茄钟 rounds 越界（0 或 9）→ 400")
    void createRejectsInvalidRounds() {
        assertThrows(ApiProblem.class, () -> studies.create(Map.of("id", STUDY, "mode", "FOCUS", "goal", 25,
            "timerKind", "POMODORO", "breakMinutes", 5, "rounds", 0)));
        assertThrows(ApiProblem.class, () -> studies.create(Map.of("id", STUDY, "mode", "FOCUS", "goal", 25,
            "timerKind", "POMODORO", "breakMinutes", 5, "rounds", 9)));
    }

    @Test
    @DisplayName("创建 C9：goal×rounds 超过 480 分钟 → 400")
    void createRejectsOverlongPlan() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.create(Map.of("id", STUDY,
            "mode", "FOCUS", "goal", 240, "timerKind", "POMODORO", "breakMinutes", 1, "rounds", 8)));
        assertEquals(400, problem.status);
        assertEquals("单次学习计划最长 480 分钟", problem.getMessage());
    }

    @Test
    @DisplayName("创建 C10：materialId 非 UUID → 400")
    void createRejectsInvalidMaterialId() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10, "materialId", "not-a-uuid")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("创建 C11：taskId 非空且非 UUID → 400")
    void createRejectsInvalidTaskId() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10, "taskId", "not-a-uuid")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("创建 C12：同一编号且字段一致 → 幂等返回详情（不重复插入）")
    void createReopensExistingIdempotently() {
        when(db.row(eq(APP_USER_LOCK), eq(UID))).thenReturn(Map.of("id", UID));
        when(db.find(previousSql(), eq(UID), eq(STUDY))).thenReturn(Optional.of(existingRow()));

        Map<String, Object> result = (Map<String, Object>) studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10));

        assertEquals(STUDY, result.get("id"));
        verify(db, never()).run(startsWith("INSERT INTO studies"), any(Object[].class));
    }

    @Test
    @DisplayName("创建 C13：同一编号但字段改变 → 409 CONFLICT")
    void createRejectsChangedRequestNumber() {
        when(db.row(eq(APP_USER_LOCK), eq(UID))).thenReturn(Map.of("id", UID));
        Map<String, Object> changed = existingRow();
        changed.put("mode", "FOCUS");
        when(db.find(previousSql(), eq(UID), eq(STUDY))).thenReturn(Optional.of(changed));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10)));

        assertEquals(409, problem.status);
        assertEquals("自习请求编号已使用", problem.getMessage());
    }

    @Test
    @DisplayName("创建 C14：已有一场活跃自习 → 409 CONFLICT")
    void createRejectsWhenActiveStudyExists() {
        when(db.row(eq(APP_USER_LOCK), eq(UID))).thenReturn(Map.of("id", UID));
        when(db.find(previousSql(), eq(UID), eq(STUDY))).thenReturn(Optional.empty());
        when(db.find(activeSql(), eq(UID))).thenReturn(Optional.of(Map.of("id", STUDY)));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.create(
            Map.of("id", STUDY, "mode", "NORMAL", "goal", 10)));

        assertEquals(409, problem.status);
        assertEquals("已有一场自习，请先恢复或结束", problem.getMessage());
        verify(db, never()).run(startsWith("INSERT INTO studies"), any(Object[].class));
    }

    @Test
    @DisplayName("创建 C15：携带 materialId / taskId → 校验归属后写入")
    void createValidatesMaterialAndTask() {
        when(db.row(eq(APP_USER_LOCK), eq(UID))).thenReturn(Map.of("id", UID));
        when(db.find(previousSql(), eq(UID), eq(STUDY))).thenReturn(Optional.empty());
        when(db.find(activeSql(), eq(UID))).thenReturn(Optional.empty());
        when(db.row(contains("FROM material WHERE id=?"), eq(MATERIAL), eq(UID), eq(UID)))
            .thenReturn(Map.of("id", MATERIAL));
        when(db.row(contains("FROM learning_tasks WHERE id=? AND owner_id=?"), eq(TASK), eq(UID)))
            .thenReturn(Map.of("id", TASK));

        studies.create(Map.of("id", STUDY, "mode", "NORMAL", "goal", 10,
            "materialId", MATERIAL, "taskId", TASK));

        verify(db).run(startsWith("INSERT INTO studies"), eq(STUDY), eq(UID), eq("NORMAL"),
            any(), any(), eq("COUNTDOWN"), any(), any(), eq(0), eq(1), eq(TASK), eq(MATERIAL));
    }

    // ─── 事件 event：V(G)=29（重放/顺序/结束态 + TICK/RESUME/PAUSE/INTERRUPT/END 状态机） ───

    @Test
    @DisplayName("事件 E1：sequence≤previous 且动作一致 → 幂等重放（不写库）")
    void eventReplaysIdempotently() {
        Map<String, Object> r = runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN");
        r.put("seq", 5);
        when(db.row(rowSql(true), eq(UID), eq(STUDY))).thenReturn(r);
        when(db.row(contains("FROM study_events"), eq(STUDY), eq(3)))
            .thenReturn(priorEvent("TICK", null));

        Map<String, Object> result = (Map<String, Object>) studies.event(
            STUDY, Map.of("action", "TICK", "seq", 3, "reason", ""));

        assertEquals(STUDY, result.get("id"));
        verify(db, never()).run(startsWith("UPDATE studies"), any(Object[].class));
        verify(db, never()).run(startsWith("INSERT INTO study_events"), any(Object[].class));
    }

    @Test
    @DisplayName("事件 E2：TICK 重放命中 GOAL 转换 → 视为一致（transformedTick）")
    void eventAllowsTransformedTickReplay() {
        Map<String, Object> r = runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN");
        r.put("seq", 5);
        when(db.row(rowSql(true), eq(UID), eq(STUDY))).thenReturn(r);
        when(db.row(contains("FROM study_events"), eq(STUDY), eq(3)))
            .thenReturn(priorEvent("GOAL", null));

        assertEquals(STUDY, ((Map<String, Object>) studies.event(
            STUDY, Map.of("action", "TICK", "seq", 3, "reason", ""))).get("id"));
        verify(db, never()).run(startsWith("UPDATE studies"), any(Object[].class));
    }

    @Test
    @DisplayName("事件 E3：重放摘要一致（digest 相等，动作不同）→ 幂等")
    void eventReplaysOnMatchingDigest() {
        Map<String, Object> r = runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN");
        r.put("seq", 5);
        when(db.row(rowSql(true), eq(UID), eq(STUDY))).thenReturn(r);
        when(db.row(contains("FROM study_events"), eq(STUDY), eq(3)))
            .thenReturn(Map.of("action", "PAUSE", "request_digest", FINGERPRINT));

        assertEquals(STUDY, ((Map<String, Object>) studies.event(
            STUDY, Map.of("action", "TICK", "seq", 3, "reason", ""))).get("id"));
        verify(db, never()).run(startsWith("UPDATE studies"), any(Object[].class));
    }

    @Test
    @DisplayName("事件 E4：重放动作不一致且无摘要 → 409 冲突")
    void eventRejectsStaleReplay() {
        Map<String, Object> r = runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN");
        r.put("seq", 5);
        when(db.row(rowSql(true), eq(UID), eq(STUDY))).thenReturn(r);
        when(db.row(contains("FROM study_events"), eq(STUDY), eq(3)))
            .thenReturn(priorEvent("PAUSE", null));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "TICK", "seq", 3, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("自习已在另一页面更新，请重新载入", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E5：重放摘要不一致 → 409 冲突")
    void eventRejectsDigestMismatch() {
        Map<String, Object> r = runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN");
        r.put("seq", 5);
        when(db.row(rowSql(true), eq(UID), eq(STUDY))).thenReturn(r);
        when(db.row(contains("FROM study_events"), eq(STUDY), eq(3)))
            .thenReturn(Map.of("action", "TICK", "request_digest", "different"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "TICK", "seq", 3, "reason", "")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("事件 E6：sequence 跳过上一序号 → 409 事件顺序无效")
    void eventRejectsSequenceGap() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "TICK", "seq", 3, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("事件顺序无效，请重新载入", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E7：已结束自习再收事件 → 409 自习已结束")
    void eventRejectsWhenEnded() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("ENDED", System.currentTimeMillis() - 100, 100, 10, 1, 1, 0, "COUNTDOWN", "总结"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "TICK", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("自习已结束", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E8：TICK 且非 RUNNING → 409 请先确认继续自习")
    void eventTickRejectsWhenNotRunning() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "TICK", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("请先确认继续自习", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E9：TICK 超出租约（后台/全屏中断）→ 转为 INTERRUPTED + INTERRUPT_LEASE")
    void eventTickExpiresLease() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - LEASE - 1000, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "TICK", "seq", 2, "reason", ""));

        verifyUpdate("INTERRUPTED");
        verifyEvent("INTERRUPT_LEASE");
    }

    @Test
    @DisplayName("事件 E10：TICK 未达目标 → 保持 RUNNING，累计已确认时长")
    void eventTickKeepsRunning() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "TICK", "seq", 2, "reason", ""));

        verifyUpdate("RUNNING");
        verifyEvent("TICK");
    }

    @Test
    @DisplayName("事件 E11：TICK 达目标且尚有轮次 → PAUSED + BREAK（进入休息）")
    void eventTickReachesGoalAndBreaks() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 599_999, 10, 1, 4, 0, "POMODORO"));

        studies.event(STUDY, Map.of("action", "TICK", "seq", 2, "reason", ""));

        verifyUpdate("PAUSED");
        verifyEvent("BREAK");
    }

    @Test
    @DisplayName("事件 E12：TICK 达目标且最后一轮 → PAUSED + GOAL")
    void eventTickReachesFinalGoal() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 2_399_999, 10, 4, 4, 0, "POMODORO"));

        studies.event(STUDY, Map.of("action", "TICK", "seq", 2, "reason", ""));

        verifyUpdate("PAUSED");
        verifyEvent("GOAL");
    }

    @Test
    @DisplayName("事件 E13：RESUME 休息未结束 → 409 休息尚未结束")
    void eventResumeRejectsDuringBreak() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 100, 10, 1, 4,
                System.currentTimeMillis() + 60_000, "POMODORO", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "RESUME", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("休息尚未结束", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E14：RESUME 休息结束且轮次未满 → 轮次+1、清除休息、RUNNING")
    void eventResumeAfterBreak() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 100, 10, 1, 4,
                System.currentTimeMillis() - 1000, "POMODORO", ""));

        studies.event(STUDY, Map.of("action", "RESUME", "seq", 2, "reason", ""));

        verifyUpdate("RUNNING");
        verifyEvent("RESUME");
        verify(db).run(contains("UPDATE studies SET state=?"), any(), any(), any(), any(), any(), any(),
            eq(2), any(), eq(STUDY));
    }

    @Test
    @DisplayName("事件 E15：RESUME 已完成全部轮次 → 409 已完成所有轮次")
    void eventResumeRejectsAllRoundsDone() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 100, 10, 4, 4,
                System.currentTimeMillis() - 1000, "POMODORO", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "RESUME", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("已完成所有轮次", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E16：RESUME 运行中且未超时 → 409 当前无法继续计时")
    void eventResumeRejectsWhileRunning() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN"));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "RESUME", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("当前无法继续计时", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E17：RESUME 已达成目标 → 409 当前无法继续计时")
    void eventResumeRejectsGoalAlreadyReached() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 600_000, 10, 1, 1, 0, "COUNTDOWN", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "RESUME", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("事件 E18：RESUME 从 PAUSED 恢复 → RUNNING")
    void eventResumeRestarts() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN", ""));

        studies.event(STUDY, Map.of("action", "RESUME", "seq", 2, "reason", ""));

        verifyUpdate("RUNNING");
        verifyEvent("RESUME");
    }

    @Test
    @DisplayName("事件 E19：RESUME 超时后继续且无理由 → 自动补充原因")
    void eventResumeAfterLeaseExpiry() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - LEASE - 1000, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "RESUME", "seq", 2, "reason", ""));

        verifyUpdate("RUNNING");
        verify(db).run(contains("INSERT INTO study_events"), eq(STUDY), any(), eq("RESUME"), any(),
            eq("确认超时后继续"), any());
    }

    @Test
    @DisplayName("事件 E20：PAUSE 非 RUNNING → 409 自习已暂停")
    void eventPauseRejectsWhenNotRunning() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "PAUSE", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("自习已暂停", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E21：PAUSE 超出租约 → INTERRUPTED + INTERRUPT_LEASE")
    void eventPauseExpiresLease() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - LEASE - 1000, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "PAUSE", "seq", 2, "reason", ""));

        verifyUpdate("INTERRUPTED");
        verifyEvent("INTERRUPT_LEASE");
    }

    @Test
    @DisplayName("事件 E22：PAUSE 未达目标 → PAUSED 且不进入休息")
    void eventPauseKeepsPaused() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "PAUSE", "seq", 2, "reason", ""));

        verifyUpdate("PAUSED");
        verifyEvent("PAUSE");
    }

    @Test
    @DisplayName("事件 E23：PAUSE 达目标且尚有轮次 → PAUSED 并进入休息（breakUntil 置为未来）")
    void eventPauseReachesGoalAndBreaks() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 599_999, 10, 1, 4, 0, "POMODORO"));

        studies.event(STUDY, Map.of("action", "PAUSE", "seq", 2, "reason", ""));

        verifyUpdate("PAUSED");
        verify(db).run(contains("UPDATE studies SET state=?"), eq("PAUSED"), any(), any(), any(), any(), any(),
            any(), argThat(v -> v instanceof Long lv && lv > 0), eq(STUDY));
    }

    @Test
    @DisplayName("事件 E24：INTERRUPT 非 RUNNING → 409 自习已暂停")
    void eventInterruptRejectsWhenNotRunning() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.event(
            STUDY, Map.of("action", "INTERRUPT", "seq", 2, "reason", "")));

        assertEquals(409, problem.status);
        assertEquals("自习已暂停", problem.getMessage());
    }

    @Test
    @DisplayName("事件 E25：INTERRUPT 运行中且未超时 → INTERRUPTED 并累计时长")
    void eventInterruptCountsElapsed() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "INTERRUPT", "seq", 2, "reason", ""));

        verifyUpdate("INTERRUPTED");
        verifyEvent("INTERRUPT");
    }

    @Test
    @DisplayName("事件 E26：INTERRUPT 运行中但已超时 → INTERRUPTED 且不累计")
    void eventInterruptExpiredDoesNotCount() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - LEASE - 1000, 500, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "INTERRUPT", "seq", 2, "reason", ""));

        verifyUpdate("INTERRUPTED");
        verifyEvent("INTERRUPT");
    }

    @Test
    @DisplayName("事件 E27：END 运行中未超时 → ENDED 并保存总结、累计时长")
    void eventEndSavesSummary() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "END", "seq", 2, "summary", "学习总结"));

        verifyUpdate("ENDED");
        verifyEvent("END");
        verify(db).run(contains("UPDATE studies SET state=?"), eq("ENDED"), any(), any(), any(),
            eq("学习总结"), any(), any(), any(), eq(STUDY));
    }

    @Test
    @DisplayName("事件 E28：END 已超时 → ENDED 但不累计超时区间")
    void eventEndExpiredDoesNotCount() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - LEASE - 1000, 500, 10, 1, 1, 0, "COUNTDOWN"));

        studies.event(STUDY, Map.of("action", "END", "seq", 2, "summary", "学习总结"));

        verifyUpdate("ENDED");
    }

    @Test
    @DisplayName("事件 E29：END 从 PAUSED 结束 → ENDED（不累计）")
    void eventEndFromPaused() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("PAUSED", System.currentTimeMillis() - 100, 500, 10, 1, 1, 0, "COUNTDOWN", ""));

        studies.event(STUDY, Map.of("action", "END", "seq", 2, "summary", "学习总结"));

        verifyUpdate("ENDED");
    }

    // ─── 补写总结 summary：V(G)=3（未结束 / 结束且保持可发布 / 结束但失去资格→撤回） ───

    @Test
    @DisplayName("总结 S1：未结束 → 409 请先结束自习")
    void summaryRejectsBeforeEnd() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(row("RUNNING", System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN", ""));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> studies.summary(STUDY, Map.of("summary", "总结")));

        assertEquals(409, problem.status);
        assertEquals("请先结束自习", problem.getMessage());
    }

    @Test
    @DisplayName("总结 S2：结束后补写合法总结 → 保持可发布（不撤回）")
    void summarySavesAndStaysEligible() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY)))
            .thenReturn(endedRow(60_000, "旧总结"));
        Map<String, Object> plain = endedRow(60_000, "新总结内容");
        plain.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(plain);

        Map<String, Object> result = (Map<String, Object>) studies.summary(STUDY, Map.of("summary", "新总结内容"));

        assertEquals(STUDY, result.get("id"));
        verify(db).run(contains("UPDATE studies SET summary=?"), eq("新总结内容"), eq(STUDY));
        verify(db, never()).run(startsWith("DELETE FROM post_reactions"), any(Object[].class));
    }

    @Test
    @DisplayName("总结 S3：结束后补写空总结失去发布资格 → 撤回已发布成果")
    void summaryRetractsWhenIneligible() {
        when(db.row(rowSql(true), eq(UID), eq(STUDY))).thenReturn(endedRow(60_000, "旧总结"));
        Map<String, Object> plain = endedRow(60_000, "");
        plain.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(plain);

        studies.summary(STUDY, Map.of("summary", ""));

        verify(db).run(contains("UPDATE studies SET summary=?"), eq(""), eq(STUDY));
        verify(db).run(startsWith("DELETE FROM post_reactions"), eq(STUDY), eq(UID));
        verify(db).run(contains("UPDATE posts SET state='DELETED'"), eq(STUDY), eq(UID));
    }

    // ─── 删除 delete：V(G)=2（非 DELETED→撤回 / 已 DELETED→幂等） ───

    @Test
    @DisplayName("删除 D1：非 DELETED → 置 DELETED 并撤回成果")
    void deleteRetractsStudy() {
        when(db.row(contains("SELECT state FROM studies WHERE id=? AND owner_id=?"), eq(STUDY), eq(UID)))
            .thenReturn(Map.of("state", "RUNNING"));

        assertEquals(Map.of("ok", true), studies.delete(STUDY));

        verify(db).run(eq("UPDATE studies SET state='DELETED' WHERE id=?"), eq(STUDY));
        verify(db).run(startsWith("DELETE FROM post_reactions"), eq(STUDY), eq(UID));
    }

    @Test
    @DisplayName("删除 D2：已 DELETED → 幂等返回，不再撤回")
    void deleteIsIdempotentWhenDeleted() {
        when(db.row(contains("SELECT state FROM studies WHERE id=? AND owner_id=?"), eq(STUDY), eq(UID)))
            .thenReturn(Map.of("state", "DELETED"));

        assertEquals(Map.of("ok", true), studies.delete(STUDY));

        verify(db, never()).run(eq("UPDATE studies SET state='DELETED' WHERE id=?"), any());
        verify(db, never()).run(startsWith("DELETE FROM post_reactions"), any(Object[].class));
    }

    // ─── 发布资格 shareReason（eligibility）：V(G)=6 ───

    @Test
    @DisplayName("发布 R1：已结束/有时长/够时长/有总结/总结够长 → eligible（null）")
    void shareReasonEligible() {
        Map<String, Object> r = endedRow(60_000, "这是学习总结");
        r.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(r);

        assertNull(studies.shareReason(STUDY, false));
    }

    @Test
    @DisplayName("发布 R2：未结束 → 请先结束自习")
    void shareReasonRequiresEnd() {
        when(db.row(rowSql(false), eq(UID), eq(STUDY)))
            .thenReturn(row("RUNNING", System.currentTimeMillis() - 100, 60_000, 10, 1, 1, 0, "COUNTDOWN", "总结"));

        assertEquals("请先结束自习", studies.shareReason(STUDY, false));
    }

    @Test
    @DisplayName("发布 R3：无已确认时长（confirmedMs≤0）→ 至少需要一段已确认的学习时间")
    void shareReasonRequiresElapsed() {
        Map<String, Object> r = endedRow(0, "这是学习总结");
        r.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(r);

        assertEquals("至少需要一段已确认的学习时间", studies.shareReason(STUDY, false));
    }

    @Test
    @DisplayName("发布 R4：事件数不足（seq<2）→ 至少需要一段已确认的学习时间")
    void shareReasonRequiresSequence() {
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(endedRow(60_000, "这是学习总结"));

        assertEquals("至少需要一段已确认的学习时间", studies.shareReason(STUDY, false));
    }

    @Test
    @DisplayName("发布 R5：时长不足 minSeconds → 有效学习时长至少需要 60 秒")
    void shareReasonRequiresMinSeconds() {
        Map<String, Object> r = endedRow(59_999, "这是学习总结");
        r.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(r);

        assertEquals("有效学习时长至少需要 60 秒", studies.shareReason(STUDY, false));
    }

    @Test
    @DisplayName("发布 R6：总结为空 → 请填写自习总结")
    void shareReasonRequiresSummary() {
        Map<String, Object> r = endedRow(60_000, "");
        r.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(r);

        assertEquals("请填写自习总结", studies.shareReason(STUDY, false));
    }

    @Test
    @DisplayName("发布 R7：总结过短 → 自习总结至少需要 5 个字符")
    void shareReasonRequiresSummaryLength() {
        Map<String, Object> r = endedRow(60_000, "短");
        r.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(r);

        assertEquals("自习总结至少需要 5 个字符", studies.shareReason(STUDY, false));
    }

    // ─── 视图 view / 详情 detail / 列表 list ───

    @Test
    @DisplayName("详情 V1：返回视图字段（eligible/eligibilityReason/studyLeaseMs/onBreak/breakMs/events）")
    void detailReturnsView() {
        when(db.row(rowSql(false), eq(UID), eq(STUDY)))
            .thenReturn(row("RUNNING", System.currentTimeMillis() - 100, 60_000, 10, 1, 1, 0, "COUNTDOWN", "总结内容"));
        when(db.list(contains("FROM study_events"), eq(STUDY)))
            .thenReturn(List.of(Map.of("seq", 1, "action", "END", "reason", "", "created", "2026-01-01")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) raw.detail(STUDY);

        assertEquals(false, result.get("eligible"));
        assertEquals("请先结束自习", result.get("eligibilityReason"));
        assertEquals(LEASE, result.get("studyLeaseMs"));
        assertEquals(false, result.get("onBreak"));
        assertEquals(0L, result.get("breakMs"));
        assertTrue(result.containsKey("events"));
        assertFalse(result.containsKey("lastMs"));
    }

    @Test
    @DisplayName("详情 V2：RUNNING 超出租约 → 视图重算为 INTERRUPTED")
    void viewRecomputesInterrupted() {
        when(db.row(rowSql(false), eq(UID), eq(STUDY)))
            .thenReturn(runningRow(System.currentTimeMillis() - LEASE - 1000, 0, 10, 1, 1, 0, "COUNTDOWN"));
        when(db.list(contains("FROM study_events"), eq(STUDY))).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) raw.detail(STUDY);

        assertEquals("INTERRUPTED", result.get("state"));
    }

    @Test
    @DisplayName("详情 V3：休息中 → onBreak=true 且 breakMs>0")
    void viewReportsBreak() {
        Map<String, Object> r = row("PAUSED", System.currentTimeMillis() - 100, 60_000, 10, 1, 4,
            System.currentTimeMillis() + 60_000, "POMODORO", "总结内容");
        r.put("seq", 2);
        when(db.row(rowSql(false), eq(UID), eq(STUDY))).thenReturn(r);
        when(db.list(contains("FROM study_events"), eq(STUDY))).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) raw.detail(STUDY);

        assertEquals(true, result.get("onBreak"));
        assertTrue(((Number) result.get("breakMs")).longValue() > 0);
    }

    @Test
    @DisplayName("列表 L1：逐条应用视图变换")
    void listReturnsView() {
        when(db.list(contains("ORDER BY updated_at DESC"), eq(UID)))
            .thenReturn(List.of(row("RUNNING", System.currentTimeMillis() - 100, 0, 10, 1, 1, 0, "COUNTDOWN", "")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) raw.list();

        assertEquals(1, result.size());
        assertEquals(false, result.get(0).get("eligible"));
    }

    // ─── helpers ───

    private void stubCreatePrereqs() {
        when(db.row(eq(APP_USER_LOCK), eq(UID))).thenReturn(Map.of("id", UID));
        when(db.find(previousSql(), eq(UID), eq(STUDY))).thenReturn(Optional.empty());
        when(db.find(activeSql(), eq(UID))).thenReturn(Optional.empty());
    }

    private void verifyInsert(String mode, String kind, int breaks, int rounds) {
        verify(db).run(startsWith("INSERT INTO studies"), eq(STUDY), eq(UID), eq(mode), any(), any(),
            eq(kind), any(), any(), eq(breaks), eq(rounds), any(), any());
    }

    private void verifyUpdate(String state) {
        verify(db).run(contains("UPDATE studies SET state=?"),
            eq(state), any(), any(), any(), any(), any(), any(), any(), eq(STUDY));
    }

    private void verifyEvent(String action) {
        verify(db).run(contains("INSERT INTO study_events"),
            eq(STUDY), any(), eq(action), any(), any(), any());
    }

    private static String rowSql(boolean lock) {
        return argThat(sql -> sql != null && sql.startsWith("SELECT id,material_id") && sql.contains("state<>'DELETED'")
            && (lock == sql.contains("FOR UPDATE")));
    }

    private static String previousSql() {
        return argThat(sql -> sql != null && sql.startsWith("SELECT id,material_id") && sql.contains("AND id=?")
            && !sql.contains("state<>'DELETED'"));
    }

    private static String activeSql() {
        return argThat(sql -> sql != null && sql.contains("AND active_owner=owner_id"));
    }

    private static Map<String, Object> row(String state, long lastMs, long confirmedMs, int goal,
            int currentRound, int rounds, long breakUntil, String timerKind, String summary) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", STUDY);
        r.put("materialId", null);
        r.put("mode", "NORMAL");
        r.put("goal", goal);
        r.put("state", state);
        r.put("confirmedMs", confirmedMs);
        r.put("lastMs", lastMs);
        r.put("seq", 1);
        r.put("summary", summary);
        r.put("timerKind", timerKind);
        r.put("courseLabel", "");
        r.put("objective", "");
        r.put("breakMinutes", 5);
        r.put("rounds", rounds);
        r.put("currentRound", currentRound);
        r.put("breakUntilMs", breakUntil);
        r.put("taskId", null);
        return r;
    }

    private static Map<String, Object> runningRow(long lastMs, long confirmedMs, int goal,
            int currentRound, int rounds, long breakUntil, String timerKind) {
        return row("RUNNING", lastMs, confirmedMs, goal, currentRound, rounds, breakUntil, timerKind, "");
    }

    private static Map<String, Object> endedRow(long confirmedMs, String summary) {
        return row("ENDED", System.currentTimeMillis(), confirmedMs, 10, 1, 1, 0, "COUNTDOWN", summary);
    }

    private static Map<String, Object> existingRow() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("state", "RUNNING");
        r.put("mode", "NORMAL");
        r.put("goal", 10);
        r.put("timerKind", "COUNTDOWN");
        r.put("breakMinutes", 0);
        r.put("rounds", 1);
        r.put("courseLabel", "");
        r.put("objective", "");
        r.put("materialId", null);
        r.put("taskId", null);
        return r;
    }

    private static Map<String, Object> priorEvent(String action, String digest) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("action", action);
        r.put("request_digest", digest);
        return r;
    }
}
