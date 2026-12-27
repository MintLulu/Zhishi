package cn.zhishi.workspace;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 学习计划（{@link LearningPlan}）白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>依据需求「学习计划模块用于管理学生个人学习任务和考试倒计时；学生可以创建、编辑普通计划和考试倒计时；
 * 班级发布的任务自动进入有效成员的学习计划；学生可以设置个人截止时间，但不得晚于班级截止时间；
 * 学习首页待办按实际生效截止时间显示任务」，对 {@link LearningPlan} 的列表 / 创建 / 更新 / 删除逐条独立路径编写用例。
 *
 * <p>约定：每个可能改变控制流的「判定点」（{@code if}/{@code else if}/三元表达式，以及
 * {@code identifier}/{@code validateDeadline}/{@code date}/{@code course}/{@code db.row FOR UPDATE} 等会抛异常的校验）
 * 计为一个判定节点，故 {@code V(G) = 判定节点数 + 1}；标题 / 备注 / 优先级 / 截止日期格式等 {@code Api.str}/
 * {@code choice}/{@code date} 的底层细分视为一个校验点，由 {@code Api} 自身覆盖。
 *
 * <pre>
 * 方法            V(G)  独立路径                 测试用例
 * list              1  L1                       listAutoInsertsClassAssignmentsAndReturnsToday
 * create           16  C1..C16                  create* (16)
 * update           11  U1..U11                  update* (11)
 * remove            2  R1..R2                   remove* (2)
 * removeTree        2  T1..T2                   removeDeletesPlanTreeRecursively / removeDeletesLeaf
 * validateDeadline  2  —                        （经 create/update 的班级截止校验覆盖）
 * </pre>
 */
class LearningPlanTest {
    private static final String OWNER = "00000000-0000-4000-8000-000000000001";
    private static final String PLAN = "00000000-0000-4000-8000-000000000101";
    private static final String EXAM = "00000000-0000-4000-8000-000000000102";
    private static final String CHILD = "00000000-0000-4000-8000-000000000103";
    private static final String PARENT = "00000000-0000-4000-8000-000000000104";
    private static final String GRAND = "00000000-0000-4000-8000-000000000105";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000201";
    private static final String REVIEW = "00000000-0000-4000-8000-000000000202";
    private static final String COMMENT = "00000000-0000-4000-8000-000000000203";
    private static final String POST = "00000000-0000-4000-8000-000000000204";
    private static final String COURSE = "00000000-0000-4000-8000-000000000301";
    private static final String CLASS = "00000000-0000-4000-8000-000000000401";

    private final MemoryStore db = new MemoryStore();
    private final LearningPlan plan = new LearningPlan(db, "Asia/Shanghai");

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(OWNER, "STUDENT", "ACTIVE", false), null, List.of()));
    }

    @AfterEach void cleanup() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    // ─── 列表 list：V(G)=1 ───

    @Test
    @DisplayName("列表 L1：自动生成班级任务并返回今日与任务（done 布尔化，按生效截止排序）")
    void listAutoInsertsClassAssignmentsAndReturnsToday() {
        task(PLAN, Map.of("title", "复习", "kind", "PLAN", "priority", "HIGH", "due_at", "2026-12-30"));
        task(EXAM, Map.of("title", "期末", "kind", "EXAM", "priority", "NORMAL", "exam_date", "2026-12-31"));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) plan.list();

        // 班级发布的任务自动进入学习计划：执行了带 class_membership 的 INSERT
        assertTrue(db.runs.stream().anyMatch(
            s -> s.contains("INSERT INTO learning_tasks") && s.contains("class_membership")));
        assertNotNull(result.get("today"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tasks = (List<Map<String, Object>>) result.get("tasks");
        assertEquals(2, tasks.size());
        assertTrue(tasks.get(0).get("done") instanceof Boolean);
        // 学习首页待办按实际生效截止时间显示：排序下推到 SQL 的 due 列
        assertNotNull(db.lastListSql);
        assertTrue(db.lastListSql.contains("ORDER BY"));
        assertTrue(db.lastListSql.contains("due"));
    }

    // ─── 创建 create：V(G)=16 ───

    @Test
    @DisplayName("创建 C1：普通待办（TASK）→ 落库 PLAN，due 取个人截止")
    void createInsertsPersonalPlan() {
        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "复习", "priority", "HIGH", "due", "2026-12-30"));

        assertEquals(PLAN, result.get("id"));
        assertEquals("TASK", result.get("kind"));
        assertEquals("PLAN", db.tasks.get(PLAN).get("kind"));
        assertEquals("2026-12-30", db.tasks.get(PLAN).get("due_at"));
        assertNull(db.tasks.get(PLAN).get("exam_date"));
    }

    @Test
    @DisplayName("创建 C2：考试倒计时（EXAM）→ 落库 EXAM，日期写 exam_date 而非 due_at")
    void createInsertsExamCountdown() {
        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", EXAM, "kind", "EXAM", "title", "期末", "priority", "NORMAL", "due", "2026-12-31"));

        assertEquals("EXAM", result.get("kind"));
        assertEquals("EXAM", db.tasks.get(EXAM).get("kind"));
        assertNull(db.tasks.get(EXAM).get("due_at"));
        assertEquals("2026-12-31", db.tasks.get(EXAM).get("exam_date"));
    }

    @Test
    @DisplayName("创建 C3：非法 id → 400")
    void createRejectsInvalidId() {
        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", "not-a-uuid", "kind", "TASK", "title", "x", "priority", "HIGH")));
        assertEquals(400, p.status);
    }

    @Test
    @DisplayName("创建 C4：班级任务（assignmentId）→ 落库 ASSIGNMENT，个人截止早于班级")
    void createInsertsClassAssignmentTask() {
        assignment(ASSIGNMENT, CLASS, "2026-12-31");

        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "assignmentId", ASSIGNMENT, "due", "2026-12-30"));

        assertEquals("CLASS", db.tasks.get(PLAN).get("source_kind"));
        assertEquals(ASSIGNMENT, db.tasks.get(PLAN).get("source_id"));
        assertEquals("2026-12-30", db.tasks.get(PLAN).get("due_at"));
        // 实际生效截止 = LEAST(个人截止, 班级截止) = 2026-12-30
        assertEquals("2026-12-30", result.get("due"));
    }

    @Test
    @DisplayName("创建 C5：个人截止晚于班级截止 → 400")
    void createRejectsPersonalDeadlineAfterClassDeadline() {
        assignment(ASSIGNMENT, CLASS, "2026-12-31");

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "assignmentId", ASSIGNMENT, "due", "2027-01-05")));

        assertEquals(400, p.status);
        assertEquals("个人截止日期不能晚于班级截止日期", p.getMessage());
        assertFalse(db.tasks.containsKey(PLAN));
    }

    @Test
    @DisplayName("创建 C6：同 id 重放 → 返回已存在任务不重复落库")
    void createReplaysIdempotently() {
        task(PLAN, Map.of("title", "复习", "kind", "PLAN", "priority", "HIGH"));

        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "复习", "priority", "HIGH"));

        assertEquals(PLAN, result.get("id"));
        assertEquals(1, db.tasks.size());
    }

    @Test
    @DisplayName("创建 C7：子任务（parentId）→ 落库含 parent_id 的待办")
    void createInsertsSubtask() {
        task(PARENT, Map.of("title", "父任务", "kind", "PLAN", "priority", "HIGH"));

        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", CHILD, "kind", "TASK", "title", "子任务", "priority", "NORMAL", "parentId", PARENT));

        assertEquals(PARENT, db.tasks.get(CHILD).get("parent_id"));
        assertEquals("PLAN", db.tasks.get(CHILD).get("kind"));
    }

    @Test
    @DisplayName("创建 C8：父任务不存在 → 404")
    void createRejectsMissingParent() {
        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", CHILD, "kind", "TASK", "title", "子任务", "priority", "NORMAL", "parentId", PARENT)));
        assertEquals(404, p.status);
    }

    @Test
    @DisplayName("创建 C9：子任务为考试 → 400 子任务只能是待办")
    void createRejectsExamSubtask() {
        task(PARENT, Map.of("title", "父", "kind", "PLAN", "priority", "HIGH"));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", CHILD, "kind", "EXAM", "title", "考试子任务", "priority", "NORMAL",
            "parentId", PARENT, "due", "2026-12-31")));

        assertEquals(400, p.status);
        assertEquals("子任务只能是待办", p.getMessage());
    }

    @Test
    @DisplayName("创建 C10：来源组合无效（comment/post 不成对或来源重复）→ 400 学习来源无效")
    void createRejectsInvalidSource() {
        Api.Problem mismatched = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "x", "priority", "HIGH", "commentId", COMMENT)));
        assertEquals(400, mismatched.status);

        Api.Problem multiple = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "x", "priority", "HIGH",
            "reviewId", REVIEW, "commentId", COMMENT, "postId", POST)));
        assertEquals(400, multiple.status);
        assertEquals("学习来源无效", multiple.getMessage());
    }

    @Test
    @DisplayName("创建 C11：复习来源（reviewId）→ 校验复习存在并落库 REVIEW 来源")
    void createLinksReviewSource() {
        review(REVIEW);

        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "来自复习", "priority", "NORMAL", "reviewId", REVIEW));

        assertEquals("REVIEW", db.tasks.get(PLAN).get("source_kind"));
        assertEquals(REVIEW, db.tasks.get(PLAN).get("source_id"));
        assertEquals("REVIEW", result.get("sourceKind"));
    }

    @Test
    @DisplayName("创建 C12：反馈来源（commentId+postId）→ 校验评论并落库 FEEDBACK 来源")
    void createLinksFeedbackSource() {
        comment(COMMENT, POST, "teacher");
        selectClass(CLASS);

        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "来自反馈", "priority", "NORMAL",
            "commentId", COMMENT, "postId", POST));

        assertEquals("FEEDBACK", db.tasks.get(PLAN).get("source_kind"));
        assertEquals(COMMENT, db.tasks.get(PLAN).get("source_id"));
        assertEquals(POST, db.tasks.get(PLAN).get("source_post"));
    }

    @Test
    @DisplayName("创建 C13：来源已关联 → 幂等返回已存在任务")
    void createReplaysLinkedSource() {
        review(REVIEW);
        task(PLAN, Map.of("title", "来自复习", "kind", "PLAN", "priority", "NORMAL",
            "source_kind", "REVIEW", "source_id", REVIEW));

        Map<?, ?> result = (Map<?, ?>) plan.create(Map.of(
            "id", EXAM, "kind", "TASK", "title", "来自复习", "priority", "NORMAL", "reviewId", REVIEW));

        assertEquals(PLAN, result.get("id"));
        assertEquals(1, db.tasks.size());
    }

    @Test
    @DisplayName("创建 C14：班级任务带 parent 或非待办 → 400 班级任务必须是独立任务")
    void createRejectsClassSubtaskOrNonTask() {
        assignment(ASSIGNMENT, CLASS, "2026-12-31");
        task(PARENT, Map.of("title", "父", "kind", "PLAN", "priority", "HIGH"));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", CHILD, "kind", "TASK", "assignmentId", ASSIGNMENT, "parentId", PARENT, "due", "2026-12-30")));

        assertEquals(400, p.status);
        assertEquals("班级任务必须是独立任务", p.getMessage());
    }

    @Test
    @DisplayName("创建 C15：考试无日期 → 400 考试计划需要日期")
    void createRejectsExamWithoutDue() {
        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", EXAM, "kind", "EXAM", "title", "期末", "priority", "NORMAL")));
        assertEquals(400, p.status);
        assertEquals("考试计划需要日期", p.getMessage());
    }

    @Test
    @DisplayName("创建 C16：课程不存在 → 404")
    void createRejectsMissingCourse() {
        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "x", "priority", "HIGH", "courseId", COURSE)));
        assertEquals(404, p.status);
    }

    @Test
    @DisplayName("创建（补充）：截止日期格式无效 / 超出范围 → 400")
    void createRejectsInvalidDue() {
        Api.Problem format = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "x", "priority", "HIGH", "due", "not-a-date")));
        assertEquals(400, format.status);

        Api.Problem range = assertThrows(Api.Problem.class, () -> plan.create(Map.of(
            "id", PLAN, "kind", "TASK", "title", "x", "priority", "HIGH", "due", "1999-12-31")));
        assertEquals(400, range.status);
        assertEquals("截止日期超出范围", range.getMessage());
    }

    // ─── 更新 update：V(G)=11 ───

    @Test
    @DisplayName("更新 U1：普通任务 → 更新标题/优先级/截止/课程并完成")
    void updatePersonalPlan() {
        task(PLAN, Map.of("title", "旧", "kind", "PLAN", "priority", "LOW", "revision", 3));
        course(COURSE, "课程");

        Map<?, ?> result = (Map<?, ?>) plan.update(PLAN, Map.of(
            "revision", 3, "done", true, "title", "新标题", "notes", "备注", "priority", "HIGH",
            "due", "2026-12-30", "courseId", COURSE));

        assertEquals("新标题", db.tasks.get(PLAN).get("title"));
        assertEquals("HIGH", db.tasks.get(PLAN).get("priority"));
        assertEquals("2026-12-30", db.tasks.get(PLAN).get("due_at"));
        assertEquals(COURSE, db.tasks.get(PLAN).get("course_id"));
        assertEquals(4, db.tasks.get(PLAN).get("revision"));
        assertNotNull(db.tasks.get(PLAN).get("completed_at"));
    }

    @Test
    @DisplayName("更新 U2：任务不存在 → 404")
    void updateRejectsMissingTask() {
        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PLAN, Map.of("revision", 1, "done", true)));
        assertEquals(404, p.status);
    }

    @Test
    @DisplayName("更新 U3：revision 不匹配 → 409 任务已更新")
    void updateRejectsStaleRevision() {
        task(PLAN, Map.of("kind", "PLAN", "revision", 3));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PLAN, Map.of("revision", 2, "done", true)));
        assertEquals(409, p.status);
        assertEquals("任务已更新，请重新载入", p.getMessage());
    }

    @Test
    @DisplayName("更新 U4：未提供 done → 400 请选择任务状态")
    void updateRejectsMissingDoneStatus() {
        task(PLAN, Map.of("kind", "PLAN", "revision", 1));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PLAN, Map.of("revision", 1)));
        assertEquals(400, p.status);
        assertEquals("请选择任务状态", p.getMessage());
    }

    @Test
    @DisplayName("更新 U5：完成有未完成子任务的父任务 → 409")
    void updateRejectsCompletingParentWithOpenChildren() {
        task(PARENT, Map.of("kind", "PLAN", "revision", 1));
        task(CHILD, Map.of("kind", "PLAN", "parent_id", PARENT, "revision", 0));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PARENT, Map.of("revision", 1, "done", true)));
        assertEquals(409, p.status);
        assertEquals("请先完成这个任务的子任务", p.getMessage());
    }

    @Test
    @DisplayName("更新 U6：重新打开子任务 → 父任务也重新打开")
    void updateReopensParentWhenSubtaskReopened() {
        task(PARENT, Map.of("kind", "PLAN", "revision", 1, "completed_at", "2026-01-01T00:00:00"));
        task(CHILD, Map.of("kind", "PLAN", "parent_id", PARENT, "revision", 1, "completed_at", "2026-01-01T00:00:00"));

        plan.update(CHILD, Map.of("revision", 1, "done", false, "title", "子任务", "priority", "NORMAL"));

        assertNull(db.tasks.get(CHILD).get("completed_at"));
        assertNull(db.tasks.get(PARENT).get("completed_at"));
    }

    @Test
    @DisplayName("更新 U7：截止日期格式无效 → 400")
    void updateRejectsInvalidDueDate() {
        task(PLAN, Map.of("kind", "PLAN", "revision", 1));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PLAN, Map.of("revision", 1, "done", false, "due", "bad-date")));
        assertEquals(400, p.status);
    }

    @Test
    @DisplayName("更新 U8：班级任务 → 更新个人截止（不晚于班级）与优先级")
    void updateClassTaskPersonalDeadline() {
        assignment(ASSIGNMENT, CLASS, "2026-12-31");
        task(PLAN, Map.of("kind", "ASSIGNMENT", "source_kind", "CLASS", "source_id", ASSIGNMENT,
            "revision", 2, "due_at", "2026-12-20"));

        Map<?, ?> result = (Map<?, ?>) plan.update(PLAN, Map.of(
            "revision", 2, "done", true, "due", "2026-12-25", "priority", "HIGH"));

        assertEquals("2026-12-25", db.tasks.get(PLAN).get("due_at"));
        assertEquals("HIGH", db.tasks.get(PLAN).get("priority"));
        assertNotNull(db.tasks.get(PLAN).get("completed_at"));
    }

    @Test
    @DisplayName("更新 U9：班级任务个人截止晚于班级 → 400")
    void updateRejectsClassDeadlineExceeded() {
        assignment(ASSIGNMENT, CLASS, "2026-12-31");
        task(PLAN, Map.of("kind", "ASSIGNMENT", "source_kind", "CLASS", "source_id", ASSIGNMENT, "revision", 2));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PLAN, Map.of(
            "revision", 2, "done", false, "due", "2027-01-05")));

        assertEquals(400, p.status);
        assertEquals("个人截止日期不能晚于班级截止日期", p.getMessage());
    }

    @Test
    @DisplayName("更新 U10：考试无日期 → 400 考试计划需要日期")
    void updateRejectsExamWithoutDue() {
        task(EXAM, Map.of("kind", "EXAM", "revision", 1, "exam_date", "2026-12-31"));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(EXAM, Map.of(
            "revision", 1, "done", false, "title", "期末", "priority", "NORMAL")));

        assertEquals(400, p.status);
    }

    @Test
    @DisplayName("更新 U11：课程不存在 → 404")
    void updateRejectsMissingCourse() {
        task(PLAN, Map.of("kind", "PLAN", "revision", 1));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.update(PLAN, Map.of(
            "revision", 1, "done", false, "title", "x", "priority", "NORMAL", "courseId", COURSE)));
        assertEquals(404, p.status);
    }

    // ─── 删除 remove：V(G)=2，removeTree：V(G)=2 ───

    @Test
    @DisplayName("删除 R1：个人任务（叶子）→ 删除")
    void removeDeletesLeaf() {
        task(PLAN, Map.of("kind", "PLAN"));

        Map<?, ?> result = (Map<?, ?>) plan.remove(PLAN);

        assertEquals(true, result.get("ok"));
        assertFalse(db.tasks.containsKey(PLAN));
    }

    @Test
    @DisplayName("删除 R2：班级任务 → 409 班级任务由教师维护")
    void removeRejectsClassTask() {
        task(PLAN, Map.of("kind", "ASSIGNMENT", "source_kind", "CLASS", "source_id", ASSIGNMENT));

        Api.Problem p = assertThrows(Api.Problem.class, () -> plan.remove(PLAN));

        assertEquals(409, p.status);
        assertEquals("班级任务由教师维护", p.getMessage());
        assertTrue(db.tasks.containsKey(PLAN));
    }

    @Test
    @DisplayName("删除 T1：带子任务的计划 → 递归删除整棵子树")
    void removeDeletesPlanTreeRecursively() {
        task(PARENT, Map.of("kind", "PLAN"));
        task(CHILD, Map.of("kind", "PLAN", "parent_id", PARENT));
        task(GRAND, Map.of("kind", "PLAN", "parent_id", CHILD));

        plan.remove(PARENT);

        assertFalse(db.tasks.containsKey(PARENT));
        assertFalse(db.tasks.containsKey(CHILD));
        assertFalse(db.tasks.containsKey(GRAND));
    }

    // ─── helpers：预置数据 ───

    private void task(String id, Map<String, Object> fields) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("id", id);
        t.put("owner_id", OWNER);
        t.put("parent_id", null);
        t.put("course_id", null);
        t.put("source_kind", null);
        t.put("source_id", null);
        t.put("source_post", null);
        t.put("assignment_id", null);
        t.put("title", "任务");
        t.put("notes", null);
        t.put("kind", "PLAN");
        t.put("priority", "NORMAL");
        t.put("due_at", null);
        t.put("exam_date", null);
        t.put("revision", 0);
        t.put("completed_at", null);
        t.put("created_at", "2026-01-01T00:00:00");
        t.putAll(fields);
        db.tasks.put(id, t);
    }

    private void assignment(String id, String classId, String due) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("id", id);
        a.put("class_id", classId);
        a.put("name", "班级任务");
        a.put("due_at", due);
        a.put("state", "ACTIVE");
        db.assignments.put(id, a);
    }

    private void review(String id) { db.reviews.put(id, Map.of("id", id, "owner_id", OWNER)); }

    private void comment(String id, String postId, String ownerId) {
        db.comments.put(id, Map.of("id", id, "post_id", postId, "owner_id", ownerId));
    }

    private void course(String id, String title) {
        db.courses.put(id, Map.of("id", id, "owner_id", OWNER, "archived", false, "title", title));
    }

    private void selectClass(String classId) {
        var request = new MockHttpServletRequest("GET", "/api/v1/learning-plan");
        request.setAttribute("cn.zhishi.classes.ClassScope.scope", classId);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    // ─── 内存 Store：模拟 LearningPlan 依赖的 SQL ───

    private static final class MemoryStore extends Store {
        final Map<String, Map<String, Object>> tasks = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> courses = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> assignments = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> reviews = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> comments = new LinkedHashMap<>();
        final List<String> runs = new ArrayList<>();
        String lastListSql;

        MemoryStore() { super(null, null); }

        @Override public Map<String, Object> row(String sql, Object... args) {
            if (sql.contains("AS assignmentState")) return view((String) args[1]);
            if (sql.contains("FROM app_user")) return Map.of("id", args[0]);
            if (sql.contains("SELECT DATE(a.due_at) AS deadline")) {
                Map<String, Object> a = assignments.get(args[0]);
                if (a == null) throw Api.missing();
                return Map.of("deadline", a.get("due_at"));
            }
            if (sql.contains("kind='PLAN'")) { // 父任务 FOR UPDATE 校验
                Map<String, Object> t = tasks.get(args[1]);
                if (t == null || !"PLAN".equals(t.get("kind")) || t.get("parent_id") != null
                        || t.get("completed_at") != null
                        || (t.get("source_kind") != null && "CLASS".equals(t.get("source_kind"))))
                    throw Api.missing();
                return Map.of("id", t.get("id"));
            }
            if (sql.contains("SELECT id,parent_id,course_id,revision")) { // 更新当前任务 FOR UPDATE
                Map<String, Object> t = tasks.get(args[0]);
                if (t == null || !Objects.equals(t.get("owner_id"), args[1])) throw Api.missing();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", t.get("id"));
                row.put("parent_id", t.get("parent_id"));
                row.put("course_id", t.get("course_id"));
                row.put("revision", t.get("revision"));
                row.put("kind", t.get("kind"));
                row.put("completed_at", t.get("completed_at"));
                row.put("source_kind", t.get("source_kind"));
                row.put("source_id", t.get("source_id"));
                return row;
            }
            if (sql.contains("FROM reviews")) {
                if (!reviews.containsKey(args[0])) throw Api.missing();
                return Map.of("id", args[0]);
            }
            if (sql.contains("FROM comments")) {
                if (!comments.containsKey(args[0])) throw Api.missing();
                return Map.of("id", args[0]);
            }
            if (sql.contains("FROM library_courses")) {
                Map<String, Object> c = courses.get(args[0]);
                if (c == null || !Objects.equals(c.get("owner_id"), args[1]) || Store.bool(c.get("archived")))
                    throw Api.missing();
                return Map.of("id", c.get("id"));
            }
            throw new AssertionError("Unexpected row: " + sql);
        }

        @Override public Optional<Map<String, Object>> find(String sql, Object... args) {
            if (sql.contains("AS assignmentState")) {
                if (sql.contains("AND t.source_kind=? AND t.source_id=?")) { // 来源幂等
                    String owner = (String) args[0];
                    String sk = (String) args[1];
                    String sid = (String) args[2];
                    return tasks.values().stream()
                        .filter(t -> Objects.equals(t.get("owner_id"), owner)
                            && Objects.equals(t.get("source_kind"), sk)
                            && Objects.equals(t.get("source_id"), sid))
                        .map(t -> view((String) t.get("id"))).findFirst();
                }
                Map<String, Object> t = tasks.get(args[1]);
                if (t == null || !Objects.equals(t.get("owner_id"), args[0])) return Optional.empty();
                return Optional.of(view((String) t.get("id")));
            }
            throw new AssertionError("Unexpected find: " + sql);
        }

        @Override public List<Map<String, Object>> list(String sql, Object... args) {
            if (sql.contains("AS assignmentState")) {
                lastListSql = sql;
                String owner = (String) args[0];
                return tasks.values().stream()
                    .filter(t -> Objects.equals(t.get("owner_id"), owner))
                    .map(t -> view((String) t.get("id")))
                    .collect(Collectors.toList());
            }
            if (sql.contains("FROM learning_tasks WHERE parent_id=?")) { // removeTree 子任务
                String parent = (String) args[0];
                String owner = (String) args[1];
                return tasks.values().stream()
                    .filter(t -> Objects.equals(t.get("parent_id"), parent) && Objects.equals(t.get("owner_id"), owner))
                    .map(t -> new LinkedHashMap<String, Object>(Map.of("id", t.get("id"))))
                    .collect(Collectors.toList());
            }
            throw new AssertionError("Unexpected list: " + sql);
        }

        @Override public int run(String sql, Object... args) {
            runs.add(sql);
            if (sql.contains("SELECT UUID()")) return 1; // 列表：自动生成班级任务（仅记录）
            if (sql.startsWith("INSERT INTO learning_tasks") && sql.contains("'ASSIGNMENT'")) {
                // 班级任务创建：id, owner, assignment, assignment, due
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("id", args[0]);
                t.put("owner_id", args[1]);
                t.put("kind", "ASSIGNMENT");
                t.put("assignment_id", args[2]);
                t.put("source_kind", "CLASS");
                t.put("source_id", args[3]);
                t.put("due_at", str(args[4]));
                t.put("priority", "NORMAL");
                t.put("revision", 0);
                t.put("created_at", "2026-01-01T00:00:00");
                tasks.put((String) args[0], t);
                return 1;
            }
            if (sql.startsWith("INSERT INTO learning_tasks")) {
                // 普通创建：id, owner, parent, course, sourceKind, sourceId, post, title, notes, kind, priority, due, examDate
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("id", args[0]);
                t.put("owner_id", args[1]);
                t.put("parent_id", args[2]);
                t.put("course_id", args[3]);
                t.put("source_kind", args[4]);
                t.put("source_id", args[5]);
                t.put("source_post", args[6]);
                t.put("title", args[7]);
                t.put("notes", args[8]);
                t.put("kind", args[9]);
                t.put("priority", args[10]);
                t.put("due_at", str(args[11]));
                t.put("exam_date", str(args[12]));
                t.put("revision", 0);
                t.put("created_at", "2026-01-01T00:00:00");
                tasks.put((String) args[0], t);
                return 1;
            }
            if (sql.contains("SET completed_at=NULL,revision=revision+1")) { // 重新打开父任务
                Map<String, Object> t = tasks.get(args[0]);
                if (t != null && t.get("completed_at") != null) {
                    t.put("completed_at", null);
                    t.put("revision", ((Number) t.get("revision")).intValue() + 1);
                }
                return 1;
            }
            if (sql.startsWith("UPDATE learning_tasks SET due_at")) { // 班级任务更新：due, priority, done, id, owner
                Map<String, Object> t = tasks.get(args[3]);
                t.put("due_at", str(args[0]));
                t.put("priority", args[1]);
                t.put("revision", ((Number) t.get("revision")).intValue() + 1);
                if ((Boolean) args[2]) t.put("completed_at", t.get("completed_at") != null ? t.get("completed_at") : "2026-01-01T00:00:00");
                else t.put("completed_at", null);
                return 1;
            }
            if (sql.startsWith("UPDATE learning_tasks SET title")) { // 普通更新：title, notes, priority, due, examDate, course, done, id, owner
                Map<String, Object> t = tasks.get(args[7]);
                t.put("title", args[0]);
                t.put("notes", args[1]);
                t.put("priority", args[2]);
                t.put("due_at", str(args[3]));
                t.put("exam_date", str(args[4]));
                t.put("course_id", args[5]);
                t.put("revision", ((Number) t.get("revision")).intValue() + 1);
                if ((Boolean) args[6]) t.put("completed_at", t.get("completed_at") != null ? t.get("completed_at") : "2026-01-01T00:00:00");
                else t.put("completed_at", null);
                return 1;
            }
            if (sql.startsWith("UPDATE recitation") || sql.startsWith("UPDATE studies")) return 1;
            if (sql.startsWith("DELETE FROM learning_tasks")) {
                tasks.remove(args[0]);
                return 1;
            }
            throw new AssertionError("Unexpected run: " + sql);
        }

        @Override public long count(String sql, Object... args) {
            if (sql.contains("parent_id=? AND completed_at IS NULL")) { // 更新：未完成子任务数
                String parent = (String) args[0];
                return tasks.values().stream()
                    .filter(t -> Objects.equals(t.get("parent_id"), parent) && t.get("completed_at") == null)
                    .count();
            }
            if (sql.contains("source_kind='CLASS'")) { // 删除：是否班级任务
                String id = (String) args[0];
                String owner = (String) args[1];
                return tasks.values().stream()
                    .filter(t -> Objects.equals(t.get("id"), id) && Objects.equals(t.get("owner_id"), owner)
                        && "CLASS".equals(t.get("source_kind")))
                    .count();
            }
            throw new AssertionError("Unexpected count: " + sql);
        }

        private Map<String, Object> view(String id) {
            Map<String, Object> t = tasks.get(id);
            if (t == null) throw Api.missing();
            Map<String, Object> a = "CLASS".equals(t.get("source_kind")) ? assignments.get(t.get("source_id")) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("parentId", t.get("parent_id"));
            row.put("title", t.get("title"));
            row.put("notes", t.get("notes"));
            row.put("kind", "EXAM".equals(t.get("kind")) ? "EXAM" : "TASK");
            row.put("priority", t.get("priority"));
            row.put("className", a == null ? null : a.get("name"));
            row.put("classId", a == null ? null : a.get("class_id"));
            row.put("classDue", a == null ? null : a.get("due_at"));
            row.put("personalDue", t.get("due_at"));
            row.put("materialId", null);
            row.put("due", effectiveDue(t, a));
            row.put("revision", t.get("revision"));
            row.put("created", t.get("created_at"));
            row.put("assignmentState", a == null ? null : a.get("state"));
            row.put("completedAt", t.get("completed_at"));
            row.put("courseId", t.get("course_id"));
            row.put("course", courseTitle((String) t.get("course_id")));
            row.put("sourceKind", t.get("source_kind"));
            row.put("sourceId", t.get("source_id"));
            row.put("sourcePost", t.get("source_post"));
            row.put("done", t.get("completed_at") != null);
            row.put("recitationId", null);
            row.put("studyId", null);
            return row;
        }

        /** 复现 COLUMNS 中「实际生效截止时间」：个人任务取个人截止/考试日期，班级任务取二者较早者。 */
        private Object effectiveDue(Map<String, Object> t, Map<String, Object> a) {
            if (a == null) return t.get("due_at") != null ? t.get("due_at") : t.get("exam_date");
            Object personal = t.get("due_at");
            Object classDue = a.get("due_at");
            if (personal == null) return classDue;
            return ((String) personal).compareTo((String) classDue) <= 0 ? personal : classDue;
        }

        private String courseTitle(String courseId) {
            if (courseId == null) return null;
            Map<String, Object> c = courses.get(courseId);
            return c == null ? null : (String) c.get("title");
        }

        /** 将 {@code LocalDate} 等日期参数规范为字符串，便于与预置的字符串日期比较。 */
        private static Object str(Object value) { return value == null ? null : value.toString(); }
    }
}
