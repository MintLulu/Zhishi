package cn.zhishi.classes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.time.Instant;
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
 * 学生入班 {@link ClassService} 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>依据需求「ACTIVE 状态的学生通过班级码加入班级」「支持一个学生加入多个班级，并通过班级选择器
 * 切换当前班级」，对 {@code join} / {@code mine} 两个模块画出流图、计算环复杂度 V(G)、列出独立路径，
 * 并为每条独立路径编写一个测试用例（Given/When/Then）。
 *
 * <p>约定：每个「校验点」（可能改变控制流的判定 / 会抛异常的校验，如学生身份、班级码、班级可加入性、
 * 成员关系状态）计为一个判定节点，故 {@code V(G) = 判定节点数 + 1}。复合判定（如
 * {@code !user.student() || !user.active()}、班级存在且 ACTIVE 且 OPEN）按一个判定节点计，
 * 其内部简单条件组合见文末「条件组合覆盖」。
 *
 * <pre>
 * 模块    V(G)  独立路径                  测试用例
 * join        6  J1..J6                  join* (7)
 * mine        1  M1                      mineListsActiveMemberships
 * </pre>
 */
class ClassJoinTest {
    private static final String UID = "00000000-0000-0000-0000-000000000001";
    private static final String CID = "00000000-0000-0000-0000-000000000010";
    private static final Instant JOINED = Instant.parse("2026-01-01T00:00:00Z");

    private final Store db = mock(Store.class);
    private final ClassService classes = new ClassService(db);
    private final ClassController controller = new ClassController(classes);

    @BeforeEach
    void student() { auth("STUDENT", "ACTIVE"); }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private void auth(String role, String status) {
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(new CurrentUser(UID, role, status, false), null, List.of()));
    }

    /** 班级码命中一个可加入的班级。 */
    private void openClass() { openClass(CID, "算法一班"); }

    private void openClass(String id, String name) {
        when(db.find(contains("class_code=?"), anyString()))
            .thenReturn(Optional.of(Map.of("id", id, "name", name, "status", "ACTIVE", "join_policy", "OPEN")));
    }

    /** 尚无该班级的成员关系。 */
    private void noMembership() { noMembership(CID); }

    private void noMembership(String id) {
        when(db.find(contains("FROM class_membership"), eq(id), eq(UID))).thenReturn(Optional.empty());
    }

    private void createdMembership(String membershipId) {
        when(db.require(startsWith("SELECT id,'STUDENT' AS member_role"), anyString()))
            .thenReturn(Map.of("id", membershipId, "member_role", "STUDENT", "state", "ACTIVE", "joined_at", JOINED));
    }

    // ─── 入班 join：V(G)=6（学生身份 / 班级码 / 班级可加入 / 已有成员关系 / 成员关系状态） ───

    @Test
    @DisplayName("入班 J1：ACTIVE 学生以有效班级码加入 → 写入 ACTIVE 成员关系并返回视图")
    void joinCreatesActiveMembership() {
        // Given 班级码带空白与大小写，规范化为大写后命中 OPEN/ACTIVE 班级
        openClass();
        noMembership();
        createdMembership("membership-new");

        // When
        Map<String, Object> result = classes.join(Map.of("joinCode", " hacker23 "));

        // Then 规范化班级码并写入 CODE 来源的 ACTIVE 成员关系
        verify(db).find(contains("class_code=?"), eq("HACKER23"));
        verify(db).run(startsWith("INSERT INTO class_membership"), anyString(), eq(CID), eq(UID));
        assertEquals("membership-new", result.get("membershipId"));
        assertEquals("STUDENT", result.get("memberRole"));
        assertEquals("ACTIVE", result.get("state"));
        assertEquals("2026-01-01T00:00:00Z", result.get("joinedAt"));
        @SuppressWarnings("unchecked")
        Map<String, Object> clazz = (Map<String, Object>) result.get("class");
        assertEquals(CID, clazz.get("id"));
        assertEquals("算法一班", clazz.get("name"));
    }

    @Test
    @DisplayName("入班 J2：教师或非 ACTIVE 学生 → 403 FORBIDDEN（仅有效学生可加入）")
    void joinRejectsNonStudentOrInactive() {
        // When + Then
        auth("TEACHER", "ACTIVE");
        ApiProblem teacher = assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "HACKER23")));
        assertEquals(403, teacher.status);
        assertEquals("FORBIDDEN", teacher.code);

        auth("STUDENT", "DISABLED");
        ApiProblem disabled = assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "HACKER23")));
        assertEquals(403, disabled.status);
        assertEquals("FORBIDDEN", disabled.code);

        verify(db, never()).run(startsWith("INSERT INTO class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("入班 J3：班级码缺失/空白 → 400 VALIDATION_ERROR")
    void joinRejectsMissingOrBlankCode() {
        assertThrows(ApiProblem.class, () -> classes.join(Map.of()));

        ApiProblem blank = assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "   ")));
        assertEquals(400, blank.status);
        assertEquals("VALIDATION_ERROR", blank.code);
        assertEquals("joinCode", blank.details.get(0).get("field"));

        verify(db, never()).find(contains("class_code=?"), anyString());
    }

    @Test
    @DisplayName("入班 J4：班级码不存在/班级停用/不开放 → 403 FORBIDDEN")
    void joinRejectsUnknownOrClosedClass() {
        // 班级码不存在
        when(db.find(contains("class_code=?"), anyString())).thenReturn(Optional.empty());
        assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "NOPE1234")));

        // 班级停用
        when(db.find(contains("class_code=?"), anyString())).thenReturn(Optional.of(
            Map.of("id", CID, "name", "算法一班", "status", "DISABLED", "join_policy", "OPEN")));
        assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "HACKER23")));

        // 班级不开放加入
        when(db.find(contains("class_code=?"), anyString())).thenReturn(Optional.of(
            Map.of("id", CID, "name", "算法一班", "status", "ACTIVE", "join_policy", "CLOSED")));
        ApiProblem closed = assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "HACKER23")));
        assertEquals(403, closed.status);
        assertEquals("FORBIDDEN", closed.code);
        assertTrue(closed.getMessage().contains("班级码无效"));

        verify(db, never()).run(startsWith("INSERT INTO class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("入班 J5：已入班学生再次加入 → 返回已有成员关系（不重复写入）")
    void joinReturnsExistingActiveMembership() {
        // Given 已存在 ACTIVE 成员关系
        openClass();
        when(db.find(contains("FROM class_membership"), eq(CID), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", "membership-existing", "member_role", "STUDENT",
                "state", "ACTIVE", "joined_at", JOINED)));

        // When
        Map<String, Object> result = classes.join(Map.of("joinCode", "hacker23"));

        // Then 幂等返回已有关系，不再 INSERT
        assertEquals("membership-existing", result.get("membershipId"));
        assertEquals("ACTIVE", result.get("state"));
        verify(db, never()).run(startsWith("INSERT INTO class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("入班 J6：成员关系已停用 → 403 FORBIDDEN（不能自行恢复）")
    void joinRejectsRemovedMembership() {
        openClass();
        when(db.find(contains("FROM class_membership"), eq(CID), eq(UID)))
            .thenReturn(Optional.of(Map.of("id", "membership-removed", "member_role", "STUDENT",
                "state", "REMOVED", "joined_at", JOINED)));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> classes.join(Map.of("joinCode", "HACKER23")));
        assertEquals(403, problem.status);
        assertEquals("FORBIDDEN", problem.code);
        assertTrue(problem.getMessage().contains("已停用"));

        verify(db, never()).run(startsWith("INSERT INTO class_membership"), any(Object[].class));
    }

    @Test
    @DisplayName("入班 J7：一个学生可加入多个班级（每个班级各自建立成员关系）")
    void studentJoinsMultipleClasses() {
        String other = "00000000-0000-0000-0000-000000000011";
        when(db.find(contains("class_code=?"), eq("CODEA123"))).thenReturn(Optional.of(
            Map.of("id", CID, "name", "算法一班", "status", "ACTIVE", "join_policy", "OPEN")));
        when(db.find(contains("class_code=?"), eq("CODEB123"))).thenReturn(Optional.of(
            Map.of("id", other, "name", "数据结构二班", "status", "ACTIVE", "join_policy", "OPEN")));
        noMembership(CID);
        noMembership(other);
        createdMembership("m");

        // When
        classes.join(Map.of("joinCode", "codeA123"));
        classes.join(Map.of("joinCode", "CODEB123"));

        // Then 两个班级各写入一条成员关系，互不覆盖
        verify(db).run(startsWith("INSERT INTO class_membership"), anyString(), eq(CID), eq(UID));
        verify(db).run(startsWith("INSERT INTO class_membership"), anyString(), eq(other), eq(UID));
    }

    // ─── 我的班级 mine：V(G)=1（过滤在 SQL 内完成，无 Java 分支） ───

    @Test
    @DisplayName("我的班级 M1：仅列出 ACTIVE 成员关系且班级 ACTIVE 的班级")
    void mineListsActiveMemberships() {
        // Given 学生加入了多个班级
        when(db.list(contains("FROM class_membership m"), eq(UID))).thenReturn(List.of(
            Map.of("membershipId", "m1", "memberRole", "STUDENT", "state", "ACTIVE",
                "joinedAt", JOINED, "classId", CID, "className", "算法一班"),
            Map.of("membershipId", "m2", "memberRole", "STUDENT", "state", "ACTIVE",
                "joinedAt", JOINED, "classId", "00000000-0000-0000-0000-000000000011", "className", "数据结构二班")));

        // When
        List<Map<String, Object>> result = classes.mine();

        // Then 映射为成员关系视图
        assertEquals(2, result.size());
        assertEquals("m1", result.get(0).get("membershipId"));
        assertEquals("ACTIVE", result.get(0).get("state"));
        assertEquals("STUDENT", result.get(0).get("memberRole"));
        @SuppressWarnings("unchecked")
        Map<String, Object> clazz = (Map<String, Object>) result.get(0).get("class");
        assertEquals(CID, clazz.get("id"));
        assertEquals("算法一班", clazz.get("name"));

        // SQL 层强制过滤：非 ACTIVE 成员关系与非 ACTIVE 班级不进列表（失去访问资格即被清除）
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(db).list(sql.capture(), eq(UID));
        assertTrue(sql.getValue().contains("m.state='ACTIVE'"));
        assertTrue(sql.getValue().contains("c.status='ACTIVE'"));
    }

    // ─── 控制器 ClassController：参数透传 + 统一响应包 ───

    @Test
    @DisplayName("控制器：mine 返回统一响应包")
    void controllerMineReturnsEnvelope() {
        when(db.list(contains("FROM class_membership m"), eq(UID))).thenReturn(List.of());

        Map<String, Object> body = controller.mine();

        assertEquals("OK", body.get("code"));
        assertTrue(body.get("data") instanceof List);
    }

    @Test
    @DisplayName("控制器：join 返回统一响应包")
    void controllerJoinReturnsEnvelope() {
        openClass();
        noMembership();
        createdMembership("m");

        Map<String, Object> body = controller.join(Map.of("joinCode", "HACKER23"));

        assertEquals("OK", body.get("code"));
        assertTrue(body.get("data") instanceof Map);
    }
}
