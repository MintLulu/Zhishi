package cn.zhishi.learning;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

final class AssessmentWorkflowContract {
    private static final Pattern EXPLANATION = Pattern.compile("为什么|为何|什么原因|原因是什么|请解释|解释一下|什么意思|假设|如果|会怎样|怎么把|如何把|怎样把|不要|不用|不必|先不|别把|先别|举例说|示例是|转述");
    private static final Pattern SET_GRADE = Pattern.compile("(?:改评为|调整为|修改为|改成|改为|改到|设为|标为|选为|评为)\\s*[「“]?(掌握|存疑|遗漏)");
    private static final Pattern REVIEW = Pattern.compile("重新看|重新评|重新判|再评|重评|重看|再看看");
    private static final Pattern ORDINAL = Pattern.compile("第\\s*([0-9]{1,3}|[一二两三四五六七八九十]{1,3})\\s*(?:个|项|点|条)");
    private static final Map<String, String> GRADES = Map.of("掌握", "MASTERED", "存疑", "UNSURE", "遗漏", "MISSED");

    static List<Map<String, String>> suggestions(JsonNode output, List<Map<String, Object>> points,
                                                  Map<String, String> passages) {
        var unique = new HashMap<String, JsonNode>();
        var duplicates = new HashSet<String>();
        for (JsonNode item : output.path("items")) {
            String id = text(item, "knowledgePointId");
            if (unique.putIfAbsent(id, item) != null) duplicates.add(id);
        }

        var valid = new ArrayList<Map<String, String>>();
        for (var point : points) {
            String id = (String) point.get("id");
            JsonNode item = unique.get(id);
            if (item == null || duplicates.contains(id)) continue;
            String result = text(item, "result");
            String reason = text(item, "reason");
            String source = text(item, "source");
            String quote = text(item, "quote");
            if (!Recitations.RESULTS.contains(result) || reason.isBlank() || reason.length() > 2000
                    || !item.path("quote").isTextual()) continue;
            if ("MISSED".equals(result)) {
                if (!"NOT_FOUND".equals(source) || !quote.isEmpty()) continue;
            } else {
                String passage = passages.get(source);
                if (passage == null || quote.isBlank() || !passage.contains(quote)) continue;
            }
            valid.add(Map.of("knowledgePointId", id, "result", result, "reason", reason,
                "source", source, "quote", quote));
        }
        return valid;
    }

    record ChatScope(String action, String target, String result) {}
    private record NameMatch(String id, int start, int end) {}

    static ChatScope chatScope(String message, String selected, List<Map<String, Object>> points) {
        Set<String> mentioned = mentionedPoints(message, points);
        if (mentioned.size() > 1 || mentioned.contains("")
                || selected != null && !mentioned.isEmpty() && !mentioned.contains(selected)) {
            return new ChatScope("CLARIFY", null, null);
        }
        String target = selected != null ? selected : mentioned.stream().findFirst().orElse(null);
        if (EXPLANATION.matcher(message).find()) return new ChatScope("EXPLAIN", target, null);
        var choice = SET_GRADE.matcher(message);
        boolean asksForReview = REVIEW.matcher(message).find();
        if (choice.find()) {
            String result = GRADES.get(choice.group(1));
            if (target == null || asksForReview || choice.find()
                    || message.matches("(?s).*(还是|或者|或许|不如|不要改).*")) {
                return new ChatScope("CLARIFY", target, null);
            }
            return new ChatScope("SET", target, result);
        }
        if (asksForReview) return new ChatScope(target == null ? "CLARIFY" : "REVIEW", target, null);
        if (message.contains("改") || message.contains("调整") || message.contains("设为")) {
            return new ChatScope("CLARIFY", target, null);
        }
        return new ChatScope("EXPLAIN", target, null);
    }

    private static Set<String> mentionedPoints(String message, List<Map<String, Object>> points) {
        var matches = new ArrayList<NameMatch>();
        for (var point : points) {
            String name = (String) point.get("pointText");
            if (name.isBlank()) continue;
            for (int from = 0; from < message.length();) {
                int start = message.indexOf(name, from);
                if (start < 0) break;
                matches.add(new NameMatch((String) point.get("id"), start, start + name.length()));
                from = start + 1;
            }
        }
        matches.sort(Comparator.comparingInt(NameMatch::start)
            .thenComparing(Comparator.comparingInt(NameMatch::end).reversed()));
        var ids = new HashSet<String>();
        int outerStart = -1;
        int outerEnd = -1;
        for (var match : matches) {
            if (match.end() < outerEnd || match.end() == outerEnd && match.start() > outerStart) continue;
            ids.add(match.id());
            outerStart = match.start();
            outerEnd = match.end();
        }
        var ordinal = ORDINAL.matcher(message);
        while (ordinal.find()) {
            int position = position(ordinal.group(1));
            ids.add(position > 0 && position <= points.size() ? (String) points.get(position - 1).get("id") : "");
        }
        return ids;
    }

    private static int position(String value) {
        if (Character.isDigit(value.charAt(0))) return Integer.parseInt(value);
        value = value.replace('两', '二');
        int tens = value.indexOf('十');
        if (tens < 0) return value.length() == 1 ? "一二三四五六七八九".indexOf(value) + 1 : 0;
        if (tens > 1 || value.length() > tens + 2) return 0;
        int high = tens == 0 ? 1 : "一二三四五六七八九".indexOf(value.charAt(0)) + 1;
        int low = tens == value.length() - 1 ? 0 : "一二三四五六七八九".indexOf(value.charAt(tens + 1)) + 1;
        return high * 10 + low;
    }

    static Optional<Map<String, String>> chatReply(JsonNode output, ChatScope scope) {
        String kind = text(output, "kind");
        String id = text(output, "knowledgePointId");
        String result = text(output, "result");
        String message = text(output, "message");
        if (message.isBlank() || message.length() > 2000) return Optional.empty();
        if (!id.isEmpty() && !id.equals(scope.target())) return Optional.empty();

        boolean accepted = switch (scope.action()) {
            case "SET" -> "CHANGE".equals(kind) && !id.isEmpty() && result.equals(scope.result());
            case "REVIEW" -> !id.isEmpty() && ("KEEP".equals(kind) || "CHANGE".equals(kind));
            case "EXPLAIN" -> "EXPLAIN".equals(kind) && (scope.target() == null || !id.isEmpty());
            case "CLARIFY" -> "CLARIFY".equals(kind);
            default -> false;
        };
        if (!accepted) return Optional.empty();

        var response = new LinkedHashMap<String, String>();
        response.put("kind", kind);
        response.put("message", message);
        if (!id.isEmpty()) response.put("knowledgePointId", id);
        if ("CHANGE".equals(kind)) {
            if (!Recitations.RESULTS.contains(result)) return Optional.empty();
            response.put("result", result);
        } else if (output.has("result")) {
            return Optional.empty();
        }
        return Optional.of(response);
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).isTextual() ? node.path(field).asText() : "";
    }

    private AssessmentWorkflowContract() {}
}
