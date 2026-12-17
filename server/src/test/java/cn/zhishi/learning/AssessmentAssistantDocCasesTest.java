package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.ai.AiRequestLimit;
import cn.zhishi.ai.DifyWorkflow;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static cn.zhishi.ai.DifyWorkflow.Operation.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** F3 迭代三测试文档模块 20：复述自动评估与默认遗漏补齐，逐条对应文档用例。 */
class AssessmentAssistantDocCasesTest {
    private static final String OWNER = "doc-case-owner";
    private static final String DRAFT_ID = "doc-case-recitation";
    private static final String BODY = "三次握手先发 SYN，再回 SYN+ACK，最后 ACK。UDP 不建立连接。四次挥手释放连接。";
    private static final DifyWorkflow.BusinessAccess PERSONAL =
        new DifyWorkflow.BusinessAccess(OWNER, null, "test-generation", false, false);
    private static final List<Map<String, Object>> THREE_POINTS = List.of(
        Map.of("id", "p1", "pointText", "TCP 三次握手"),
        Map.of("id", "p2", "pointText", "UDP 无连接"),
        Map.of("id", "p3", "pointText", "TCP 四次挥手"));
    private final ObjectMapper json = new ObjectMapper();
    private final Recitations recitations = mock(Recitations.class);
    private final Materials materials = mock(Materials.class);
    private final DifyWorkflow workflow = mock(DifyWorkflow.class);
    private final AssessmentAssistant assistant =
        new AssessmentAssistant(recitations, materials, workflow, new AiRequestLimit(10));

    @BeforeEach
    void prepare() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(OWNER, "STUDENT", "ACTIVE", false), null, List.of()));
        when(recitations.detail(DRAFT_ID)).thenReturn(Map.of(
            "flow", "F3_V02", "stage", "ASSESS", "mode", "CHALLENGE", "versionId", "version",
            "revision", 7, "body", BODY, "supplementBody", "", "content", "传输层讲义", "classId", ""));
        when(materials.pointRows("version")).thenReturn(THREE_POINTS);
        when(workflow.usedSource(PERSONAL)).thenReturn(Map.of("source", "PERSONAL"));
        when(workflow.configured(OWNER)).thenReturn(true);
        when(workflow.businessAccess(eq(OWNER), nullable(String.class), anyString(), eq(""))).thenReturn(PERSONAL);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    private void aiReturns(Map<String, ?> output) {
        when(workflow.run(eq(PERSONAL), eq(PREASSESS), anyMap())).thenReturn(Optional.of(json.valueToTree(output)));
    }

    private static Map<String, String> rated(String id, String result, String quote) {
        return Map.of("knowledgePointId", id, "result", result, "reason", "依据复述判断", "source", "INDEPENDENT", "quote", quote);
    }

    private Map<?, ?> run() {
        return (Map<?, ?>) assistant.preassessment(DRAFT_ID, Map.of("revision", 7));
    }

    private static List<String> field(Map<?, ?> reply, String name) {
        return ((List<?>) reply.get("items")).stream().map(item -> String.valueOf(((Map<?, ?>) item).get(name))).toList();
    }

    @Test
    void case1EmptyOutputKeepsPreviousResult() {
        aiReturns(Map.of("items", List.of()));
        var reply = run();
        assertEquals(false, reply.get("available"));
        assertEquals("本次未取得有效评语，已保留上次结果，可继续手选", reply.get("message"));
        assertEquals(List.of(), reply.get("items"));
        verify(recitations, never()).savePreassessment(anyString(), anyInt(), anyMap(), anyList());
    }

    @Test
    void case2FeedbackOnlyIsShownWithoutFillingMissed() {
        aiReturns(Map.of("items", List.of(), "feedback", "整体讲得比较完整，建议补充挥手过程。"));
        var reply = run();
        assertEquals(true, reply.get("available"));
        assertEquals(List.of(), reply.get("items"), "只有总体评语时不补任何遗漏");
        assertEquals("整体讲得比较完整，建议补充挥手过程。", reply.get("feedback"));
    }

    @Test
    void case3NoKnowledgePointsMeansNothingToFill() {
        when(materials.pointRows("version")).thenReturn(List.of());
        aiReturns(Map.of("items", List.of(rated("p1", "MASTERED", "三次握手先发 SYN")), "feedback", "评语"));
        var reply = run();
        assertEquals(true, reply.get("available"));
        assertEquals(List.of(), reply.get("items"), "没有知识点时不进入补齐，也不接受不属于本材料的评定");
    }

    @Test
    void case4AllPointsRatedAddsNoMissed() {
        when(materials.pointRows("version")).thenReturn(List.of(THREE_POINTS.get(0)));
        aiReturns(Map.of("items", List.of(rated("p1", "MASTERED", "三次握手先发 SYN"))));
        var reply = run();
        assertEquals(List.of("MASTERED"), field(reply, "result"));
    }

    @Test
    void case5UnratedPointsAreFilledAsMissed() {
        aiReturns(Map.of("items", List.of(rated("p1", "MASTERED", "三次握手先发 SYN"))));
        var reply = run();
        assertEquals(List.of("p1", "p2", "p3"), field(reply, "knowledgePointId"));
        assertEquals(List.of("MASTERED", "MISSED", "MISSED"), field(reply, "result"));
        assertEquals(List.of("INDEPENDENT", "NOT_FOUND", "NOT_FOUND"), field(reply, "source"));
        assertEquals("复述中未涉及该知识点，默认记为遗漏。", field(reply, "reason").get(1));
        verify(recitations).savePreassessment(eq(DRAFT_ID), eq(7), anyMap(), eq(List.of()));
    }

    @Test
    void blackboxFullRecitationRatesEveryPointWithoutDefaults() {
        aiReturns(Map.of("items", List.of(rated("p1", "MASTERED", "三次握手先发 SYN"),
            rated("p2", "MASTERED", "UDP 不建立连接"), rated("p3", "UNSURE", "四次挥手释放连接"))));
        var reply = run();
        assertEquals(List.of("MASTERED", "MASTERED", "UNSURE"), field(reply, "result"));
        assertFalse(field(reply, "reason").stream().anyMatch(reason -> reason.contains("默认记为遗漏")));
    }

    @Test
    void blackboxOffTopicRecitationMarksEveryPointMissed() {
        var missed = List.of("p1", "p2", "p3").stream().map(id -> Map.of("knowledgePointId", id, "result", "MISSED",
            "reason", "复述与材料无关", "source", "NOT_FOUND", "quote", "")).toList();
        aiReturns(Map.of("items", missed));
        assertEquals(List.of("MISSED", "MISSED", "MISSED"), field(run(), "result"));
    }

    @Test
    void blackboxUnconfiguredAiLeavesManualChoice() {
        when(workflow.businessAccess(eq(OWNER), nullable(String.class), anyString(), eq("")))
            .thenReturn(new DifyWorkflow.BusinessAccess(OWNER, null, null, false, false));
        var reply = run();
        assertEquals(false, reply.get("available"));
        assertEquals("AI 预评尚未配置，可继续手选", reply.get("message"));
        verify(workflow, never()).run(any(DifyWorkflow.BusinessAccess.class), any(), anyMap());
    }

    @Test
    void blackboxFailedAiCallLeavesManualChoice() {
        when(workflow.run(eq(PERSONAL), eq(PREASSESS), anyMap())).thenReturn(Optional.empty());
        var reply = run();
        assertEquals(false, reply.get("available"));
        assertEquals("AI 预评暂不可用，可重试或继续手选", reply.get("message"));
    }
}
