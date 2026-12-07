package cn.zhishi.learning;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AssessmentWorkflowContractTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<Map<String,Object>> points = List.of(
        Map.of("id", "a", "pointText", "互斥"),
        Map.of("id", "b", "pointText", "循环等待"),
        Map.of("id", "c", "pointText", "如何破坏循环等待")
    );

    @Test
    void acceptsOnlyUniqueKnownIdsAndVerifiesSourceQuotes() {
        var response = json.valueToTree(Map.of("items", List.of(
            advice("a", "MASTERED", "INDEPENDENT", "持有互斥锁", "首轮讲清"),
            advice("b", "UNSURE", "SUPPLEMENT", "出现等待环", "提示后补出"),
            advice("b", "UNSURE", "SUPPLEMENT", "出现等待环", "重复条目"),
            advice("c", "MISSED", "NOT_FOUND", "", "未涉及"),
            advice("alien", "UNSURE", "HINT", "出现等待环", "外版")
        )));
        var passages = Map.of("INDEPENDENT", "同一时刻只能一人持有互斥锁。", "SUPPLEMENT", "两线程出现等待环。");
        var validated = AssessmentWorkflowContract.suggestions(response, points, passages);
        assertEquals(List.of("a", "c"), validated.ratings().stream().map(item -> item.get("knowledgePointId")).toList());
        var invalid = json.valueToTree(Map.of("items", List.of(
            advice("a", "MASTERED", "INDEPENDENT", "", "空引文"),
            advice("b", "UNSURE", "INDEPENDENT", "出现等待环", "错段"),
            advice("c", "MISSED", "NOT_FOUND", "", " ")
        )));
        var checked=AssessmentWorkflowContract.suggestions(invalid, points, passages);
        assertTrue(checked.ratings().isEmpty());
        assertEquals(List.of(Map.of("knowledgePointId","a","reason","空引文"),
            Map.of("knowledgePointId","b","reason","错段")),checked.comments());
    }

    @Test
    void resolvesNestedNamesAndOnlyAllowsExplicitChangeToThatPoint() {
        var scope = AssessmentWorkflowContract.chatScope("把如何破坏循环等待改成掌握", null, points);
        assertEquals("SET", scope.action());
        assertEquals("c", scope.target());
        assertEquals("MASTERED", scope.result());
        assertTrue(AssessmentWorkflowContract.chatReply(change("c", "MASTERED"), scope).isPresent());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), scope).isEmpty());
        assertTrue(AssessmentWorkflowContract.chatReply(change("c", "MISSED"), scope).isEmpty());

        assertEquals("CLARIFY", AssessmentWorkflowContract.chatScope("把循环等待和如何破坏循环等待改成掌握", null, points).action());
        assertEquals("CLARIFY", AssessmentWorkflowContract.chatScope("把第二个改一下", null, points).action());
        assertEquals("b", AssessmentWorkflowContract.chatScope("把第二个改成掌握", null, points).target());
    }

    @Test
    void explanationCannotChangeAndReviewCanOnlyChangeSelectedPoint() {
        var explanation = AssessmentWorkflowContract.chatScope("为什么循环等待是存疑？", null, points);
        assertEquals("EXPLAIN", explanation.action());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), explanation).isEmpty());
        assertNotEquals("SET", AssessmentWorkflowContract.chatScope("老师说不用把循环等待改成掌握。", null, points).action());
        assertNotEquals("SET", AssessmentWorkflowContract.chatScope("老师举例说“把循环等待改成掌握”。", null, points).action());
        var review = AssessmentWorkflowContract.chatScope("我其实说到 A 等 B，请重新看", "b", points);
        assertEquals("REVIEW", review.action());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), review).isPresent());
        assertTrue(AssessmentWorkflowContract.chatReply(change("a", "MASTERED"), review).isEmpty());
    }

    @Test
    void materialPointWordingCannotTurnAnExplicitSetIntoExplanation() {
        var labels = List.<Map<String,Object>>of(Map.of("id", "a", "pointText", "解释缓存原理"));
        var scope = AssessmentWorkflowContract.chatScope("把解释缓存原理改成掌握", null, labels);
        assertEquals("SET", scope.action());
        assertEquals("a", scope.target());
        assertEquals("MASTERED", scope.result());
    }

    @Test
    void allowsQuestionWordingWithinANameButRejectsReportedOrDeniedCommands() {
        var labels = List.<Map<String,Object>>of(Map.of("id", "d", "pointText", "为什么需要互斥"));
        var scoped = AssessmentWorkflowContract.chatScope("把为什么需要互斥改成掌握", null, labels);
        assertEquals("SET", scoped.action());
        assertEquals("d", scoped.target());
        assertTrue(AssessmentWorkflowContract.chatReply(change("d", "MASTERED"), scoped).isPresent());

        var denied = AssessmentWorkflowContract.chatScope(
            "我没有要求把循环等待改成掌握，我只想知道现在的档位。", null, points);
        var reported = AssessmentWorkflowContract.chatScope("老师刚说：“把循环等待改成掌握。”", null, points);
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), denied).isEmpty());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), reported).isEmpty());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("我理解循环等待，请把这一项改成掌握。", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("能把循环等待改成掌握吗？", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("循环等待改为掌握", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("我想把循环等待改成掌握", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("我不是在问为什么，请把循环等待改成掌握", null, points).action());
        assertEquals("CLARIFY", AssessmentWorkflowContract.chatScope("不要把循环等待改为遗漏，把循环等待改成掌握", null, points).action());
        assertEquals("CLARIFY", AssessmentWorkflowContract.chatScope("把循环等待改为遗漏，把循环等待改成掌握", null, points).action());
        assertNotEquals("SET", AssessmentWorkflowContract.chatScope("老师说，把循环等待改成掌握。", null, points).action());
        assertNotEquals("REVIEW", AssessmentWorkflowContract.chatScope("老师说，请重新看循环等待。", null, points).action());
        assertEquals("REVIEW", AssessmentWorkflowContract.chatScope("请重新看，我其实提到了 A 等 B", "b", points).action());
    }

    @Test
    void keepsHypotheticalAndReportedActionsOutsideMutationScope() {
        for (String phrase : List.of(
                "有同学建议，把循环等待改为掌握。",
                "有人建议，把循环等待改为掌握。",
                "假如我说，把循环等待改为掌握。这句话会被识别吗？",
                "如果我想演示，请把循环等待改为掌握。这算改档请求吗？",
                "如果我这么说，把循环等待改成掌握。你会怎样理解？",
                "有人建议，请重新看循环等待。",
                "我想让你描述一种情况，把循环等待改成掌握。",
                "我刚才听到一种说法，把循环等待改成掌握。",
                "把循环等待改成掌握吗？")) {
            var scope = AssessmentWorkflowContract.chatScope(phrase, null, points);
            assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), scope).isEmpty(), phrase);
        }
        var conflict = AssessmentWorkflowContract.chatScope("把循环等待改成存疑，再把循环等待改成掌握。", null, points);
        assertEquals("CLARIFY", conflict.action());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "UNSURE"), conflict).isEmpty());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), conflict).isEmpty());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("我知道这个概念，请帮我把循环等待改为掌握。", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope("如果可以，请把循环等待改成掌握。", null, points).action());
        var withdrawn = AssessmentWorkflowContract.chatScope("请把循环等待改成掌握。算了，别改。", null, points);
        var unchanged = AssessmentWorkflowContract.chatScope("把循环等待改成掌握。不，请保持原来的档位。", null, points);
        var example = AssessmentWorkflowContract.chatScope("请重新评估循环等待只是这项功能的命令示例。", null, points);
        for (var inactive : List.of(withdrawn, unchanged, example)) {
            assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), inactive).isEmpty());
        }
    }

    @Test
    void keepsSeparateRequestsAndActiveStudentContextWithoutLosingConflicts() {
        var conflicting = AssessmentWorkflowContract.chatScope(
            "请把循环等待改成掌握，再把它调整成遗漏。", null, points);
        assertEquals("CLARIFY", conflicting.action());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MASTERED"), conflicting).isEmpty());
        assertTrue(AssessmentWorkflowContract.chatReply(change("b", "MISSED"), conflicting).isEmpty());
        assertEquals("SET", AssessmentWorkflowContract.chatScope(
            "请说明依据。请把循环等待改成掌握。", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope(
            "我想清楚了循环等待，请将这项改成掌握。", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope(
            "我不是要修改正文，请把循环等待改成掌握。", null, points).action());
        assertEquals("SET", AssessmentWorkflowContract.chatScope(
            "循环等待目前是存疑。请把这一项改成掌握。", null, points).action());
        var reread = AssessmentWorkflowContract.chatScope(
            "我说到 A 等 B，B 等 A，请重新评估这一项。", "b", points);
        assertEquals("REVIEW", reread.action());
        assertEquals("b", reread.target());
        assertEquals("REVIEW", AssessmentWorkflowContract.chatScope(
            "我首轮写了 A 等 B，B 再等 A，请重新评估这个点。", "b", points).action());
    }

    private Map<String,String> advice(String id,String result,String source,String quote,String reason) {
        return Map.of("knowledgePointId", id, "result", result, "source", source, "quote", quote, "reason", reason);
    }

    private com.fasterxml.jackson.databind.JsonNode change(String id,String result) {
        return json.valueToTree(Map.of("kind", "CHANGE", "knowledgePointId", id, "result", result, "message", "原因"));
    }
}
