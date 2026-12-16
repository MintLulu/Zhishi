package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.ai.AiRequestLimit;
import cn.zhishi.ai.DifyWorkflow;
import cn.zhishi.ai.Suggestions;
import cn.zhishi.common.ApiSupport.ApiProblem;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static cn.zhishi.ai.DifyWorkflow.Operation.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AssessmentAssistantTest {
    private static final String OWNER = "assessment-test-owner";
    private static final String DRAFT_ID = "recitation-test-id";
    private static final String POINT = "point-id";
    private static final String CLASS = "test-class";
    private static final DifyWorkflow.BusinessAccess PERSONAL =
        new DifyWorkflow.BusinessAccess(OWNER, null, "test-generation", false, false);
    private final ObjectMapper json = new ObjectMapper();
    private final Recitations recitations = mock(Recitations.class);
    private final Materials materials = mock(Materials.class);
    private final DifyWorkflow workflow = mock(DifyWorkflow.class);
    private final AiRequestLimit limits = new AiRequestLimit(10);
    private final AssessmentAssistant assistant = new AssessmentAssistant(recitations, materials, workflow, limits);
    private final AtomicInteger revision = new AtomicInteger(7);

    @BeforeEach
    void prepare() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(OWNER, "STUDENT", "ACTIVE", false), null, List.of()));
        when(recitations.detail(DRAFT_ID)).thenAnswer(call -> Map.of(
            "flow", "F3_V02", "stage", "ASSESS", "mode", "CHALLENGE", "versionId", "version",
            "revision", revision.get(), "body", "", "supplementBody", "缓存能复用数据。", "content", "缓存参考", "classId", CLASS));
        when(materials.pointRows("version")).thenReturn(List.of(Map.of("id", POINT, "pointText", "缓存")));
        when(workflow.usedSource(PERSONAL)).thenReturn(Map.of("source","PERSONAL"));
        when(workflow.configured(OWNER)).thenReturn(true);
        when(workflow.businessAccess(eq(OWNER), nullable(String.class), anyString(), eq(""))).thenReturn(PERSONAL);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void validatesCitationsAndChatScopeUsingTheCurrentOwnerWithoutChangingDraft() {
        var valid = Map.of("knowledgePointId", POINT, "result", "UNSURE",
            "reason", "提示后补出", "source", "SUPPLEMENT", "quote", "缓存能复用数据。");
        when(workflow.run(eq(PERSONAL), eq(PREASSESS), anyMap())).thenAnswer(call -> {
            Map<String, ?> input = call.getArgument(2);
            assertFalse(input.containsKey("operation"));
            assertEquals("缓存能复用数据。", input.get("supplementBody"));
            return Optional.of(json.valueToTree(Map.of("items", List.of(valid))));
        });
        assertEquals(Map.of("available", true, "revision", 7, "items", List.of(valid),"usedSource",Map.of("source","PERSONAL")),
            assistant.preassessment(DRAFT_ID, Map.of("revision", 7)));

        when(workflow.run(eq(PERSONAL), eq(CHAT), anyMap())).thenAnswer(call -> {
            Map<String, ?> input = call.getArgument(2);
            assertFalse(input.containsKey("operation"));
            return Optional.of(json.valueToTree(Map.of(
                "kind", "CHANGE", "knowledgePointId", POINT, "result", "MASTERED", "message", "按选择更新")));
        });
        var explanation = (Map<?, ?>) assistant.chat(DRAFT_ID, chat("为什么第一个是存疑？"));
        assertEquals(false, explanation.get("available"));
        assertFalse(explanation.containsKey("result"));
        var change = (Map<?, ?>) assistant.chat(DRAFT_ID, chat("把第一个改成掌握"));
        assertEquals(true, change.get("available"));
        assertEquals(POINT, change.get("knowledgePointId"));
        assertEquals("MASTERED", change.get("result"));
        assertEquals(7, revision.get());
        verify(recitations, times(6)).detail(DRAFT_ID);
        verify(recitations).savePreassessment(eq(DRAFT_ID),eq(7),anyMap(),eq(List.of()));
        verify(recitations).saveAssessmentChat(eq(DRAFT_ID),eq(7),anyMap());
    }

    @Test
    void rechecksBothDraftRevisionsAfterWorkflowReturns() {
        when(workflow.run(eq(PERSONAL), any(), anyMap())).thenAnswer(call -> {
            revision.incrementAndGet();
            return Optional.empty();
        });
        var oldPreassessment = assertThrows(ApiProblem.class,
            () -> assistant.preassessment(DRAFT_ID, Map.of("revision", 7)));
        assertEquals("REVISION_CONFLICT", oldPreassessment.code);
        var oldChat = assertThrows(ApiProblem.class, () -> assistant.chat(DRAFT_ID, chat("把第一个改成掌握")));
        assertEquals("REVISION_CONFLICT", oldChat.code);
        assertEquals(9, revision.get());
        verify(recitations, times(4)).detail(DRAFT_ID);
    }

    @Test
    void legacyChecksNewFlowFirstThenReadinessThenStageAndUsesTheSameWorkflow() {
        var legacy = new Suggestions(recitations, workflow, limits);
        assertEquals(Map.of("enabled", true), legacy.status(null));
        when(workflow.configured(OWNER)).thenReturn(false);
        when(workflow.businessAccess(eq(OWNER), nullable(String.class), anyString(), eq("")))
            .thenReturn(new DifyWorkflow.BusinessAccess(OWNER, null, null, false, false));
        assertEquals(409, assertThrows(ApiProblem.class, () -> legacy.suggest(DRAFT_ID, Map.of())).status);

        var record = new LinkedHashMap<String, Object>(Map.of("stage", "DRAFT", "text", "复述正文", "points", List.of("缓存")));
        when(recitations.detail("legacy")).thenReturn(record);
        assertEquals(false, ((Map<?, ?>) legacy.suggest("legacy", Map.of())).get("available"));
        when(workflow.configured(OWNER)).thenReturn(true);
        when(workflow.businessAccess(eq(OWNER), nullable(String.class), anyString(), eq(""))).thenReturn(PERSONAL);
        assertEquals(409, assertThrows(ApiProblem.class, () -> legacy.suggest("legacy", Map.of())).status);

        record.put("stage", "ASSESS");
        when(workflow.run(PERSONAL, SUGGEST, Map.of("points", List.of("缓存"), "recitation", "复述正文")))
            .thenReturn(Optional.of(json.valueToTree(Map.of("suggestion", "补充例子"))));
        assertEquals(Map.of("available", true, "suggestion", "补充例子"), legacy.suggest("legacy", Map.of()));
    }

    @Test
    void legacyDoesNotReturnASuggestionForAChangedOrDeletedRecitation() {
        var legacy = new Suggestions(recitations, workflow, limits);
        var original = Map.<String, Object>of(
            "stage", "ASSESS", "revision", 4, "text", "原首轮", "points", List.of("缓存"));
        var updated = Map.<String, Object>of(
            "stage", "ASSESS", "revision", 5, "text", "新首轮", "points", List.of("缓存"));
        when(recitations.detail("changed")).thenReturn(original, updated);
        when(recitations.detail("deleted")).thenReturn(original)
            .thenThrow(new ApiProblem(404, "NOT_FOUND", "记录不存在"));
        when(workflow.run(eq(PERSONAL), eq(SUGGEST), anyMap()))
            .thenReturn(Optional.of(json.valueToTree(Map.of("suggestion", "原首轮建议"))));

        assertEquals(409, assertThrows(ApiProblem.class, () -> legacy.suggest("changed", Map.of())).status);
        assertEquals(404, assertThrows(ApiProblem.class, () -> legacy.suggest("deleted", Map.of())).status);
    }

    @Test
    void fillsUnmentionedPointsAsDefaultMissedOnlyAfterAtLeastOneValidRating() {
        when(materials.pointRows("version")).thenReturn(List.of(
            Map.of("id", "a", "pointText", "缓存复用"),
            Map.of("id", "b", "pointText", "缓存失效")));
        var valid = Map.of("knowledgePointId", "a", "result", "MASTERED",
            "reason", "补充提到复用", "source", "SUPPLEMENT", "quote", "缓存能复用数据。");
        when(workflow.run(eq(PERSONAL), eq(PREASSESS), anyMap()))
            .thenReturn(Optional.of(json.valueToTree(Map.of("items", List.of(valid)))));

        var reply = (Map<?, ?>) assistant.preassessment(DRAFT_ID, Map.of("revision", 7));
        assertEquals(true, reply.get("available"));
        var items = (List<?>) reply.get("items");
        assertEquals(2, items.size());
        assertEquals(valid, items.get(0));
        var missing = (Map<?, ?>) items.get(1);
        assertEquals("b", missing.get("knowledgePointId"));
        assertEquals("MISSED", missing.get("result"));
        assertEquals("NOT_FOUND", missing.get("source"));
        assertEquals("", missing.get("quote"));
        assertTrue(String.valueOf(missing.get("reason")).contains("默认记为遗漏"));
        verify(recitations).savePreassessment(eq(DRAFT_ID), eq(7), anyMap(), eq(List.of()));
    }

    @Test
    void doesNotFillMissedWhenNoValidRatingWasValidated() {
        when(materials.pointRows("version")).thenReturn(List.of(
            Map.of("id", "a", "pointText", "缓存复用"),
            Map.of("id", "b", "pointText", "缓存失效")));
        var bad = Map.of("knowledgePointId", "a", "result", "MASTERED",
            "reason", "只有一个术语", "source", "SUPPLEMENT", "quote", "不存在的引文");
        when(workflow.run(eq(PERSONAL), eq(PREASSESS), anyMap()))
            .thenReturn(Optional.of(json.valueToTree(Map.of("items", List.of(bad), "feedback", "整体反馈"))));

        var reply = (Map<?, ?>) assistant.preassessment(DRAFT_ID, Map.of("revision", 7));
        assertEquals(true, reply.get("available"));
        assertEquals(List.of(), reply.get("items"));
        assertEquals(List.of(Map.of("knowledgePointId", "a", "reason", "只有一个术语")), reply.get("comments"));
    }

    @Test
    void staleClassConsentDoesNotStartAnyAssessmentWorkflow() {
        when(workflow.businessAccess(OWNER, CLASS, DRAFT_ID, "expired-class-consent"))
            .thenReturn(new DifyWorkflow.BusinessAccess(OWNER, CLASS, null, true, true));

        var preassessment = (Map<?,?>) assistant.preassessment(DRAFT_ID,
            Map.of("revision", 7, "classConsent", "expired-class-consent"));
        var chatInput = new LinkedHashMap<>(chat("把第一个改成掌握"));
        chatInput.put("classConsent", "expired-class-consent");
        var chat = (Map<?,?>) assistant.chat(DRAFT_ID, chatInput);
        for (var reply : List.of(preassessment, chat)) {
            assertEquals(false, reply.get("available"));
            assertEquals(true, reply.get("refreshAiSource"));
        }
        verify(workflow, never()).run(any(DifyWorkflow.BusinessAccess.class), any(), anyMap());
    }

    private Map<String, Object> chat(String message) {
        return Map.of("revision", revision.get(), "message", message, "selections", List.of());
    }
}
