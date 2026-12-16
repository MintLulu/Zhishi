package cn.zhishi.learning;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExamTutorTest {
    private final ObjectMapper json = new ObjectMapper();

    private static Map<String, Object> row(String id, String text, String version, String material, String chapter) {
        var row = new HashMap<String, Object>();
        row.put("knowledgePointId", id);
        row.put("pointText", text);
        row.put("versionId", version);
        row.put("materialId", "m-" + version);
        row.put("materialTitle", material);
        row.put("chapterTitle", chapter);
        return row;
    }

    @Test void dedupeMergesSameIdAndIdenticalTextButKeepsSources() {
        var items = ExamTutor.dedupe(List.of(
            row("p1", "TCP 三次握手 建立连接。", "v1", "网络 A", "第一章"),
            row("p1", "TCP 三次握手 建立连接。", "v1", "网络 A", "第二章"),
            row("p2", "ＴＣＰ  三次握手 建立连接", "v2", "网络 B", "第二章"),
            row("p3", "TCP 四次挥手 断开连接", "v2", "网络 B", "第二章"),
            row("p4", "  ", "v2", "网络 B", "第二章")));
        assertEquals(2, items.size());
        assertEquals("p1", items.get(0).knowledgePointId());
        assertEquals(3, items.get(0).sources().size(), "同 ID 不同章节和逐字相同文本都保留来源");
        assertEquals(Set.of("p1", "p2"), new HashSet<>(items.get(0).sources().stream().map(s -> s.get("knowledgePointId")).toList()));
        assertEquals("p3", items.get(1).knowledgePointId());
    }

    @Test void dedupeDoesNotMergeMerelySimilarText() {
        var items = ExamTutor.dedupe(List.of(
            row("p1", "进程是资源分配的基本单位", "v1", "OS", "1"),
            row("p2", "线程是调度的基本单位", "v1", "OS", "1")));
        assertEquals(2, items.size());
    }

    @Test void excerptCentersOnThePointAndRespectsLimit() {
        String body = "开头".repeat(500) + "关键句：哈希表平均查找时间复杂度为 O(1)。" + "结尾".repeat(500);
        String excerpt = ExamTutor.excerpt(body, "哈希表平均查找时间复杂度为O(1)", 300);
        assertEquals(300, excerpt.length());
        assertTrue(excerpt.contains("哈希表平均查找"));
        assertEquals("短文", ExamTutor.excerpt("短文", "x", 300));
        assertTrue(ExamTutor.excerpt("无关".repeat(400), "找不到的内容啊啊", 100).startsWith("无关"));
        assertEquals("", ExamTutor.excerpt(null, "x", 100));
    }

    @Test void turnMessageRejectsLeakedPointAndExtraFields() throws Exception {
        String point = "哈希表平均查找时间复杂度为 O(1)";
        assertEquals(Optional.of("说说哈希表查找为什么快？"),
            ExamTutor.turnMessage(json.readTree("{\"message\":\" 说说哈希表查找为什么快？ \"}"), "ASK", point));
        assertTrue(ExamTutor.turnMessage(json.readTree("{\"message\":\"请回答：" + point + "。\"}"), "ASK", point).isEmpty());
        assertTrue(ExamTutor.turnMessage(json.readTree("{\"message\":\"" + point + "\"}"), "HINT", point).isPresent());
        assertTrue(ExamTutor.turnMessage(json.readTree("{\"message\":\"x\",\"answer\":\"y\"}"), "ASK", point).isEmpty());
        assertTrue(ExamTutor.turnMessage(json.readTree("{\"message\":\"\"}"), "ASK", point).isEmpty());
        assertTrue(ExamTutor.turnMessage(null, "ASK", point).isEmpty());
    }

    @Test void suggestionsValidateSeqEvidenceAndDowngradeWithoutEvidence() throws Exception {
        var turns = Map.of(1, Set.of(2, 3), 2, Set.of(5), 3, Set.of(7));
        var value = json.readTree("""
            {"items":[
              {"seq":1,"result":"MASTERED","reason":"讲清了定义","confidence":"HIGH","evidence":[3,3]},
              {"seq":2,"result":"MISSED","reason":"没有涉及","confidence":"MEDIUM","evidence":[]},
              {"seq":3,"result":"MASTERED","reason":"引用别的题","confidence":"HIGH","evidence":[2]},
              {"seq":9,"result":"MASTERED","reason":"未请求","confidence":"HIGH","evidence":[]},
              {"seq":1,"result":"MISSED","reason":"重复","confidence":"HIGH","evidence":[]}
            ]}""");
        var result = ExamTutor.suggestions(value, turns);
        assertEquals(Set.of(2), result.keySet(), "seq 1 重复、seq 3 引用别题证据、seq 9 未请求都被丢弃");
        assertEquals("UNSURE", result.get(2).result(), "证据为空不允许给确定结论");
    }

    @Test void suggestionsAcceptValidItems() throws Exception {
        var turns = Map.of(1, Set.of(2, 3), 2, Set.of(5));
        var value = json.readTree("""
            {"items":[
              {"seq":1,"result":"MASTERED","reason":"讲清了定义","confidence":"HIGH","evidence":[3,3]},
              {"seq":2,"result":"MISSED","reason":"没有涉及","confidence":"MEDIUM","evidence":[]},
              {"seq":2,"result":"BAD","reason":"x","confidence":"HIGH","evidence":[]}
            ]}""");
        var result = ExamTutor.suggestions(value, turns);
        assertEquals(new ExamTutor.Suggestion("MASTERED", "讲清了定义", "HIGH", List.of(3)), result.get(1));
        assertFalse(result.containsKey(2), "重复 seq 一律丢弃");

        var single = ExamTutor.suggestions(json.readTree("""
            {"items":[{"seq":2,"result":"MISSED","reason":"没有涉及","confidence":"MEDIUM","evidence":[]}]}"""), turns);
        assertEquals(new ExamTutor.Suggestion("UNSURE", "没有涉及", "LOW", List.of()), single.get(2), "无证据不允许确定结论");
        assertTrue(ExamTutor.suggestions(json.readTree("{\"items\":{}}"), turns).isEmpty());
    }

    @Test void fallbacksNeverRevealWholePointInQuestionAndHintsGrow() {
        var item = new ExamTutor.Item("p", "v", "材料", "二叉搜索树中序遍历得到有序序列", List.of());
        String question = ExamTutor.fallbackQuestion(item, 1, 3);
        assertTrue(question.contains("1/3"));
        assertFalse(question.contains(item.pointText()));
        String first = ExamTutor.fallbackHint(item, 0), second = ExamTutor.fallbackHint(item, 1);
        assertTrue(second.length() > first.length());
        assertFalse(ExamTutor.fallbackHint(item, 9).contains(item.pointText()));
    }

    @Test void turnRequestKeepsOnlyRecentDialogue() {
        var item = new ExamTutor.Item("p", "v", "材料", "知识点", List.of());
        var dialogue = new ArrayList<Map<String, Object>>();
        for (int i = 1; i <= 12; i++) dialogue.add(Map.of("seq", i));
        var request = ExamTutor.turnRequest("课程", "HINT", 2, 5, item, "参考", dialogue, "  ");
        assertEquals("2/5", request.get("position"));
        assertEquals(8, ((List<?>) request.get("dialogue")).size());
        assertFalse(request.containsKey("studentMessage"));
    }
}
