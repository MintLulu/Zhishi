package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.classes.ClassScope;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 复述 AI 对话问答 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>覆盖 {@link Recitations#savePreassessment}（预评估追问）与 {@link Recitations#saveAssessmentChat}
 * （评估对话）及其共享的 {@code lockAssessmentResult} 守卫：对话必须发生在「已进入自评的 DRAFT 复述」上，
 * 按修订号乐观锁校验，且材料失效（不可读）后不可继续对话；对话历史累积写入 {@code ai_result}，
 * 预评估追问写入 {@code recitation_followups} 并按问题去重。进入自评的守卫见
 * {@link RecitationsChallengeTest}（evaluate），这里只把「已进入自评」作为前置状态。
 *
 * <pre>
 * 方法                    V(G)  独立路径              测试用例
 * saveAssessmentChat       6  A1..A6                 firstChatStoresSingleReply、appendChatKeepsHistory、
 *                                                    chatRejectsStaleRevision、chatRejectsBeforeAssessment、
 *                                                    chatRejectsBeforeStarted、chatRejectsInaccessibleMaterial
 * savePreassessment        2  P1..P2                 preassessmentStoresFollowups、preassessmentWithoutQuestions
 * </pre>
 */
class RecitationsAiChatTest {
    private static final String VERSION = "22222222-2222-4222-8222-222222222222";
    private static final String RECITATION = "33333333-3333-4333-8333-333333333333";
    private static final String FLOW = Recitations.F3_FLOW;
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String LOCK = "SELECT * FROM recitation WHERE id=? AND user_id=? AND deleted=FALSE FOR UPDATE";

    private final Store db = mock(Store.class);
    private final Materials materials = mock(Materials.class);
    private final Reviews reviews = mock(Reviews.class);
    private final ExpressionAnalysis analysis = mock(ExpressionAnalysis.class);
    private final ClassScope scope = mock(ClassScope.class);
    private final Recitations recitations = new Recitations(db, materials, reviews, analysis, scope);

    @BeforeEach void stubJson() {
        when(db.json(any())).thenAnswer(inv -> toJson(inv.getArgument(0)));
        when(db.listJson(any())).thenAnswer(inv -> fromJsonList(inv.getArgument(0)));
        when(db.jsonObject(any())).thenAnswer(inv -> fromJsonObject(inv.getArgument(0)));
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private void login(String id, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id, role, "ACTIVE", false), null, List.of()));
    }

    private void stubLockedDraft(int revision, String aiResult, boolean started) {
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(aiRow(revision, aiResult, started));
        when(materials.accessible(VERSION)).thenReturn(true);
    }

    // ─── 评估对话 saveAssessmentChat：V(G)=6 ───

    @Test
    @DisplayName("对话 A1：首次对话（无历史）→ ai_result 写入 chats")
    void firstChatStoresSingleReply() {
        login("learner", "STUDENT");
        stubLockedDraft(1, null, true);

        recitations.saveAssessmentChat(RECITATION, 1, Map.of("role", "assistant", "content", "你好"));

        var captured = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("UPDATE recitation SET ai_result=?"), captured.capture(), eq(RECITATION));
        Map<String, Object> stored = fromJsonObject(captured.getValue());
        assertEquals(1, ((List<?>) stored.get("chats")).size());
    }

    @Test
    @DisplayName("对话 A2：追加对话 → 保留历史并新增")
    void appendChatKeepsHistory() {
        login("learner", "STUDENT");
        String existing = toJson(Map.of("chats", List.of(Map.of("role", "user", "content", "第一问"))));
        stubLockedDraft(1, existing, true);

        recitations.saveAssessmentChat(RECITATION, 1, Map.of("role", "assistant", "content", "回答"));

        var captured = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("UPDATE recitation SET ai_result=?"), captured.capture(), eq(RECITATION));
        Map<String, Object> stored = fromJsonObject(captured.getValue());
        assertEquals(2, ((List<?>) stored.get("chats")).size());
    }

    @Test
    @DisplayName("对话 A3：修订号不一致 → 409")
    void chatRejectsStaleRevision() {
        login("learner", "STUDENT");
        stubLockedDraft(2, null, true);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.saveAssessmentChat(RECITATION, 1, Map.of("role", "assistant", "content", "你好")));

        assertEquals(409, problem.status);
        assertEquals("REVISION_CONFLICT", problem.code);
        verify(db, never()).run(startsWith("UPDATE recitation SET ai_result"), any(Object[].class));
    }

    @Test
    @DisplayName("对话 A4：已完成（非 DRAFT）→ 409")
    void chatRejectsBeforeStarted() {
        login("learner", "STUDENT");
        Map<String, Object> row = aiRow(1, null, true);
        row.put("state", "COMPLETED");
        when(db.row(eq(LOCK), eq(RECITATION), eq("learner"))).thenReturn(row);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.saveAssessmentChat(RECITATION, 1, Map.of("role", "assistant", "content", "你好")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("对话 A5：未进入自评 → 409")
    void chatRejectsBeforeAssessment() {
        login("learner", "STUDENT");
        stubLockedDraft(1, null, false);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.saveAssessmentChat(RECITATION, 1, Map.of("role", "assistant", "content", "你好")));

        assertEquals(409, problem.status);
    }

    @Test
    @DisplayName("对话 A6：材料不可读 → 404")
    void chatRejectsInaccessibleMaterial() {
        login("learner", "STUDENT");
        stubLockedDraft(1, null, true);
        when(materials.accessible(VERSION)).thenReturn(false);

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> recitations.saveAssessmentChat(RECITATION, 1, Map.of("role", "assistant", "content", "你好")));

        assertEquals(404, problem.status);
    }

    // ─── 预评估 savePreassessment：V(G)=2（有无追问问题）───

    @Test
    @DisplayName("预评估 P1：带追问问题 → 按问题去重写入 followups + preassessment")
    void preassessmentStoresFollowups() {
        login("learner", "STUDENT");
        stubLockedDraft(1, null, true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "评语");

        recitations.savePreassessment(RECITATION, 1, result, List.of("为什么", "为什么", "如何推导"));

        verify(db, times(2)).run(contains("INSERT INTO recitation_followups"), eq(RECITATION), anyString(), anyString());

        var captured = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("UPDATE recitation SET ai_result=?"), captured.capture(), eq(RECITATION));
        @SuppressWarnings("unchecked")
        Map<String, Object> preassessment = (Map<String, Object>) fromJsonObject(captured.getValue()).get("preassessment");
        assertEquals("评语", preassessment.get("summary"));
        assertEquals(2, ((List<?>) preassessment.get("followups")).size());
    }

    @Test
    @DisplayName("预评估 P2：无追问 → 仅写 preassessment")
    void preassessmentWithoutQuestions() {
        login("learner", "STUDENT");
        stubLockedDraft(1, null, true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "评语");

        recitations.savePreassessment(RECITATION, 1, result, List.of());

        verify(db, never()).run(contains("INSERT INTO recitation_followups"), any(Object[].class));

        var captured = ArgumentCaptor.forClass(String.class);
        verify(db).run(sqlContaining("UPDATE recitation SET ai_result=?"), captured.capture(), eq(RECITATION));
        @SuppressWarnings("unchecked")
        Map<String, Object> preassessment = (Map<String, Object>) fromJsonObject(captured.getValue()).get("preassessment");
        assertEquals("评语", preassessment.get("summary"));
        assertFalse(preassessment.containsKey("followups"));
    }

    // ─── helpers ───

    private static Map<String, Object> aiRow(int revision, String aiResult, boolean started) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("f3_flow", FLOW);
        row.put("state", "DRAFT");
        row.put("assessment_started", started);
        row.put("version_id", VERSION);
        row.put("revision", revision);
        row.put("ai_result", aiResult);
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

    private static String toJson(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static List<String> fromJsonList(Object value) {
        try { return value == null ? List.of() : JSON.readValue(value.toString(), new TypeReference<List<String>>() {}); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static Map<String, Object> fromJsonObject(Object value) {
        try { return value == null ? null : JSON.readValue(value.toString(), new TypeReference<Map<String, Object>>() {}); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
}
