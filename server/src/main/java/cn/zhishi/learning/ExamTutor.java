package cn.zhishi.learning;

import com.fasterxml.jackson.databind.JsonNode;
import java.text.Normalizer;
import java.util.*;

/**
 * F3 课程备考：材料文本处理、知识点去重、模型上下文与回退文案、AI 输出校验。
 * 全部为纯函数，便于单元测试；不记录任何正文日志。
 */
final class ExamTutor {
    static final int MAX_POINTS = 80;
    static final int EVAL_BATCH = 8;
    static final int TURN_REFERENCE = 1500;
    static final int EVAL_REFERENCE = 1200;
    static final int DIALOGUE_WINDOW = 8;
    static final Set<String> RESULTS = Set.of("MASTERED", "UNSURE", "MISSED");
    static final Set<String> CONFIDENCE = Set.of("HIGH", "MEDIUM", "LOW");

    private ExamTutor() {}

    /** 一个去重后的备考题目；sources 保留每个来源知识点，确认时逐一写入自评。 */
    record Item(String knowledgePointId, String versionId, String materialTitle, String pointText,
                List<Map<String, Object>> sources) {}

    record Suggestion(String result, String reason, String confidence, List<Integer> evidence) {}

    /** 只把同一知识点（同 ID）和逐字相同（空白、全半角规范化后）的知识点合并，不按相似标题合并。 */
    static List<Item> dedupe(List<Map<String, Object>> rows) {
        var byId = new LinkedHashMap<String, Item>();
        var byText = new HashMap<String, Item>();
        var items = new ArrayList<Item>();
        for (var row : rows) {
            String id = (String) row.get("knowledgePointId");
            String text = (String) row.get("pointText");
            if (id == null || text == null || text.isBlank()) continue;
            var source = new LinkedHashMap<String, Object>();
            source.put("knowledgePointId", id);
            source.put("versionId", row.get("versionId"));
            source.put("materialId", row.get("materialId"));
            source.put("materialTitle", row.get("materialTitle"));
            source.put("chapterTitle", row.get("chapterTitle"));
            var existing = byId.get(id);
            if (existing == null) existing = byText.get(normalize(text));
            if (existing != null) {
                if (existing.sources().stream().noneMatch(s -> sameSource(s, source))) existing.sources().add(source);
                byId.putIfAbsent(id, existing);
                continue;
            }
            var item = new Item(id, (String) row.get("versionId"), (String) row.get("materialTitle"), text.strip(),
                new ArrayList<>(List.of(source)));
            byId.put(id, item);
            byText.put(normalize(text), item);
            items.add(item);
        }
        return items;
    }

    private static boolean sameSource(Map<String, Object> a, Map<String, Object> b) {
        return Objects.equals(a.get("knowledgePointId"), b.get("knowledgePointId"))
            && Objects.equals(a.get("chapterTitle"), b.get("chapterTitle"));
    }

    static String normalize(String text) {
        String value = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        value = value.replaceAll("\\s+", " ").strip();
        return value.replaceAll("[。．.;；,，:：!！?？]+$", "");
    }

    /** 在材料正文中定位知识点附近的片段，作为该点的参考上下文；找不到时取开头。 */
    static String excerpt(String body, String point, int limit) {
        if (body == null || body.isBlank()) return "";
        String text = body.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n{3,}", "\n\n").strip();
        if (text.length() <= limit) return text;
        int at = locate(text, point == null ? "" : point.replaceAll("\\s+", ""));
        int start = at < 0 ? 0 : Math.max(0, Math.min(at - limit / 3, text.length() - limit));
        return text.substring(start, start + limit);
    }

    private static int locate(String text, String point) {
        String compact = text.replaceAll("\\s+", "");
        for (int size : new int[] {16, 10, 6, 4}) {
            if (point.length() < size) continue;
            for (int offset = 0; offset + size <= point.length(); offset += Math.max(1, size / 2)) {
                int found = compact.indexOf(point.substring(offset, offset + size));
                if (found >= 0) return Math.min(text.length() - 1, original(text, found));
            }
        }
        return -1;
    }

    /** 把去掉空白后的位置映射回原文位置。 */
    private static int original(String text, int compactIndex) {
        int seen = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) continue;
            if (seen++ == compactIndex) return i;
        }
        return text.length() - 1;
    }

    static String cue(String point) {
        String text = point.strip();
        int size = Math.max(4, text.length() / 3);
        return text.length() <= size ? text : text.substring(0, size) + "……";
    }

    static String fallbackQuestion(Item item, int position, int total) {
        return "第 " + position + "/" + total + " 题（来自《" + item.materialTitle() + "》）：请用自己的话讲讲与「"
            + cue(item.pointText()) + "」有关的知识点——它是什么、为什么、怎么用，都可以说。";
    }

    static String fallbackHint(Item item, int hintsUsed) {
        String text = item.pointText().strip();
        int size = Math.min(text.length() - 1, Math.max(4, text.length() * (hintsUsed + 2) / 4));
        String shown = size <= 0 ? text : text.substring(0, size) + "……";
        return "提示：这一点出自《" + item.materialTitle() + "》，可以从「" + shown + "」继续往下讲。";
    }

    static String fallbackClarify() {
        return "这道题要求你用自己的话说明线索指向的知识点，可以讲定义、原因、步骤或举例。"
            + "不确定的部分直接说“不确定”即可，也可以点“要提示”。";
    }

    static Map<String, Object> turnRequest(String courseTitle, String task, int position, int total, Item item,
                                           String reference, List<Map<String, Object>> dialogue, String message) {
        var point = new LinkedHashMap<String, Object>();
        point.put("materialTitle", item.materialTitle());
        point.put("pointText", item.pointText());
        point.put("reference", reference);
        var request = new LinkedHashMap<String, Object>();
        request.put("courseTitle", courseTitle);
        request.put("task", task);
        request.put("position", position + "/" + total);
        request.put("point", point);
        request.put("dialogue", dialogue.size() > DIALOGUE_WINDOW
            ? dialogue.subList(dialogue.size() - DIALOGUE_WINDOW, dialogue.size()) : dialogue);
        if (message != null && !message.isBlank()) request.put("studentMessage", message);
        return request;
    }

    /** EXAM_TURN 只允许 {"message": 非空、≤1000 字}；不得原样泄露整条知识点（ASK 时）。 */
    static Optional<String> turnMessage(JsonNode value, String task, String pointText) {
        if (value == null || !value.isObject() || value.size() != 1 || !value.path("message").isTextual()) {
            return Optional.empty();
        }
        String message = value.path("message").textValue().strip();
        if (message.isEmpty() || message.length() > 1000) return Optional.empty();
        if ("ASK".equals(task) && pointText.strip().length() >= 8
                && normalize(message).contains(normalize(pointText))) return Optional.empty();
        return Optional.of(message);
    }

    static Map<String, Object> evalRequest(String courseTitle, List<Map<String, Object>> items) {
        var request = new LinkedHashMap<String, Object>();
        request.put("courseTitle", courseTitle);
        request.put("items", items);
        return request;
    }

    /**
     * 逐项校验 EXAM_EVAL 输出：seq 必须是本批请求的知识点且只出现一次；档位与置信度合法；
     * 理由非空且 ≤300 字；证据只能引用该点自己的对话序号。不合格的项丢弃，由学生手动评定。
     */
    static Map<Integer, Suggestion> suggestions(JsonNode value, Map<Integer, Set<Integer>> turnsByPoint) {
        var result = new LinkedHashMap<Integer, Suggestion>();
        if (value == null || !value.isObject() || !value.path("items").isArray()) return result;
        var counts = new HashMap<Integer, Integer>();
        for (var item : value.path("items")) {
            if (item.path("seq").canConvertToInt()) counts.merge(item.path("seq").intValue(), 1, Integer::sum);
        }
        for (var item : value.path("items")) {
            if (!item.isObject() || !item.path("seq").isIntegralNumber()) continue;
            int seq = item.path("seq").intValue();
            if (!turnsByPoint.containsKey(seq) || counts.get(seq) != 1) continue;
            String grade = item.path("result").asText("");
            String reason = item.path("reason").asText("").strip();
            String confidence = item.path("confidence").asText("");
            if (!RESULTS.contains(grade) || reason.isEmpty() || reason.length() > 300
                    || !CONFIDENCE.contains(confidence)) continue;
            var evidence = new ArrayList<Integer>();
            boolean valid = true;
            for (var turn : item.path("evidence")) {
                if (!turn.isIntegralNumber() || !turnsByPoint.get(seq).contains(turn.intValue())) { valid = false; break; }
                if (!evidence.contains(turn.intValue())) evidence.add(turn.intValue());
            }
            if (!valid) continue;
            // 证据不足时不允许给出“已掌握/未掌握”的确定结论。
            if (evidence.isEmpty() && !"UNSURE".equals(grade)) {
                grade = "UNSURE";
                confidence = "LOW";
            }
            result.put(seq, new Suggestion(grade, reason, confidence, evidence));
        }
        return result;
    }
}
