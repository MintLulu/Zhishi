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
    private static final String ORDINAL_NUMBER = "([0-9]{1,3}|[一二两三四五六七八九十]{1,3})";
    private static final String ORDINAL_POINT = "第\\s*" + ORDINAL_NUMBER + "\\s*(?:个|项|点|条)";
    private static final String REQUEST_PREFIX =
        "(?:(?:请帮我|请你|请|麻烦你|麻烦|帮我|我想|我希望|能不能|能否|可以|能|然后|先|再)\\s*)?";
    private static final String POINT_REFERENCE =
        "(?:本项|这(?:个|一)?(?:知识点|项|点)|这(?:一)?个|该(?:知识点|项|点)|它|" + ORDINAL_POINT + ")";
    private static final String POINT_MENTION = "(?:[“「]?" + POINT_REFERENCE + "[”」]?\\s*)?";
    private static final String GRADE_ACTION = "(?:改评为|调整为|调整成|调整到|修改为|改成|改为|改到|换成|设为|标为|选为|评为)"
        + "\\s*[「“]?(?<grade>掌握|存疑|遗漏)[」”]?";
    private static final Pattern SET_GRADE = Pattern.compile(
        REQUEST_PREFIX + "(?:(?:把|将|给)\\s*)?" + POINT_MENTION
        + GRADE_ACTION + "(?:吧|吗|好吗)?[。！？!?\\s]*");
    private static final Pattern GRADE_MENTION = Pattern.compile("(?:改|调|设|标|评|归|定|算|选|记|换)[^，。！？]{0,8}(?:掌握|存疑|遗漏)");
    private static final Pattern QUESTION_END = Pattern.compile("(?:吗|[？?])[？?！!\\s]*$");
    private static final Pattern POLITE_REQUEST = Pattern.compile("请|麻烦|帮我|我想|我希望|能|可以");
    private static final Pattern REVIEW = Pattern.compile(
        REQUEST_PREFIX + "(?:重新看|重新评估|重新评价|重新评|重新判断|重新判读|再评|重评|重看|再看看)"
        + "(?:一下|一次|一遍)?\\s*" + POINT_MENTION + "(?:一下|一次|一遍|吧|吗|好吗)?[。！？!?\\s]*");
    private static final Pattern QUESTION = Pattern.compile("为什么|为何|什么原因|原因是什么|请解释|说明依据|解释依据|解释一下|什么意思|会怎样|怎么把|如何把|怎样把");
    private static final Pattern REPORT = Pattern.compile("(?:老师|同学|有人|别人|文档|材料|课件)(?:刚刚?|之前|曾)?(?:说|讲|写|提到|建议)|举例说|示例是|命令示例|转述|引述|引用|原话|听(?:人|同学|老师|别人)?说|听到");
    private static final Pattern HYPOTHETICAL = Pattern.compile("如果(?!\\s*(?:可以|方便))|假如|假设|倘若|要是|举个例");
    private static final Pattern PERSONAL_CONTEXT = Pattern.compile(
        "我(?:理解|明白|知道|清楚|想清楚|不是在问|补充|想说明|(?:首轮|补充时|其实|刚才|已经)?(?:已经)?(?:讲|说|提|写))|如果(?:可以|方便)");
    private static final Pattern BODY_ONLY_DENIAL = Pattern.compile(
        "我(?:并)?不是(?:要|想)(?:修改|改写|改动)(?:复述|首轮|补充)?(?:正文|文本|原文)(?:本身)?");
    private static final Pattern GRADE_OBSERVATION = Pattern.compile(
        "本项(?:目前|当前|现在)?(?:的档位)?(?:是|为)(?:掌握|存疑|遗漏)");
    private static final Pattern RETRACT = Pattern.compile("算了|撤回|别改|别重评|保持原来|保持原样|保持原档|维持原档|不用了");
    private static final Pattern DENIAL = Pattern.compile("(?:没有要求|没要求|没让|并不是要|不是要|不要|不用|不必|不需要|先不|先别|别把|不想要?).*(?:改|调整|设为|重新看|重新评|再评|重评)");
    private static final Pattern ORDINAL = Pattern.compile(ORDINAL_POINT);
    private static final Map<String, String> GRADES = Map.of("掌握", "MASTERED", "存疑", "UNSURE", "遗漏", "MISSED");

    record Preassessment(List<Map<String,String>> ratings, List<Map<String,String>> comments) {}

    static Preassessment suggestions(JsonNode output, List<Map<String, Object>> points,
                                                  Map<String, String> passages) {
        var unique = new HashMap<String, JsonNode>();
        var duplicates = new HashSet<String>();
        for (JsonNode item : output.path("items")) {
            String id = text(item, "knowledgePointId");
            if (unique.putIfAbsent(id, item) != null) duplicates.add(id);
        }

        var valid = new ArrayList<Map<String, String>>();
        var comments = new ArrayList<Map<String,String>>();
        for (var point : points) {
            String id = (String) point.get("id");
            JsonNode item = unique.get(id);
            if (item == null || duplicates.contains(id)) continue;
            String result = text(item, "result");
            String reason = text(item, "reason");
            String source = text(item, "source");
            String quote = text(item, "quote");
            if (!Recitations.RESULTS.contains(result) || reason.isBlank() || reason.length() > 2000) continue;
            String passage = passages.get(source);
            boolean supported = item.path("quote").isTextual() && ("MISSED".equals(result)
                ? "NOT_FOUND".equals(source) && quote.isEmpty()
                : passage != null && !quote.isBlank() && passage.contains(quote));
            if (!supported) {
                comments.add(Map.of("knowledgePointId",id,"reason",reason));
                continue;
            }
            valid.add(Map.of("knowledgePointId", id, "result", result, "reason", reason,
                "source", source, "quote", quote));
        }
        return new Preassessment(valid,comments);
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
        String directive = message;
        if (target != null) {
            for (var point : points) {
                if (target.equals(point.get("id"))) {
                    String name = (String) point.get("pointText");
                    if (!name.isBlank()) directive = message.replace(name, "本项");
                    break;
                }
            }
        }
        if (REPORT.matcher(directive).find() || HYPOTHETICAL.matcher(directive).find()) {
            return new ChatScope("EXPLAIN", target, null);
        }

        String result = null;
        boolean asksForReview = false;
        boolean conflicting = false;
        boolean denied = false;
        boolean explanatory = false;
        boolean unclearLead = false;
        boolean declaredContext = false;
        boolean unmatchedGrade = false;
        for (String text : directive.split("[，,；;。\\n]+")) {
            String clause = text.strip();
            if (clause.isEmpty()) continue;
            boolean discussesBodyOnly = BODY_ONLY_DENIAL.matcher(clause).matches();
            denied |= !discussesBodyOnly && DENIAL.matcher(clause).find() || RETRACT.matcher(clause).find();
            boolean asksQuestion = QUESTION.matcher(clause).find()
                || QUESTION_END.matcher(clause).find() && !POLITE_REQUEST.matcher(clause).lookingAt();
            var grade = SET_GRADE.matcher(clause);
            if (!asksQuestion && grade.matches()) {
                String next = GRADES.get(grade.group("grade"));
                conflicting |= result != null && !result.equals(next);
                result = next;
            } else if (!asksQuestion && REVIEW.matcher(clause).matches()) {
                asksForReview = true;
            } else {
                explanatory |= asksQuestion;
                boolean mentionsGrade = GRADE_MENTION.matcher(clause).find();
                unmatchedGrade |= !asksQuestion && mentionsGrade;
                declaredContext |= discussesBodyOnly || GRADE_OBSERVATION.matcher(clause).matches()
                    || PERSONAL_CONTEXT.matcher(clause).lookingAt() || asksQuestion && !mentionsGrade;
                if (result == null && !asksForReview && !declaredContext) unclearLead = true;
            }
        }


        if (result != null || asksForReview) {
            if (target == null || denied || conflicting || unclearLead || unmatchedGrade
                    || result != null && asksForReview) {
                return new ChatScope("CLARIFY", target, null);
            }
            return new ChatScope(result != null ? "SET" : "REVIEW", target, result);
        }
        if (denied || explanatory) return new ChatScope("EXPLAIN", target, null);
        if (directive.contains("改") || directive.contains("调整") || directive.contains("设为")) {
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
