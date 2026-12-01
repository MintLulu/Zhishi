package cn.zhishi.material;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Deterministic suggestions from the material itself, always requiring human confirmation. */
@Component
public class LocalKnowledgePointParser implements KnowledgePointParser {
    private static final int MAX_POINTS = 15;
    private static final Pattern PREFIX = Pattern.compile(
        "^\\s*(?:#{1,6}\\s+|(?:\\d+[.、)]|[（(]\\d+[)）]|[一二三四五六七八九十百]+[、.．]|[-*+•])\\s*)");
    private static final Pattern IMPORTANT = Pattern.compile(
        "是指|是一种|定义为|本质是|作用是|原理|区别|因为|因此|导致|相比|defined as|refers to|because|in contrast",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE = Pattern.compile("[。！？!?；;]|(?<=\\.)\\s+");

    @Override
    public ParseResult parse(String materialText) {
        if (materialText == null || materialText.isBlank()) return result(List.of());
        String text = materialText.replaceAll("(?s)\\x60{3}.*?\\x60{3}|~~~.*?~~~", "");
        var selected = new LinkedHashMap<String, String>();
        var prose = new ArrayList<String>();
        for (String line : text.split("\\R")) {
            if (PREFIX.matcher(line).find()) add(selected, PREFIX.matcher(line).replaceFirst(""));
            else prose.add(line);
        }
        String paragraphs = String.join("\n", prose);
        for (String sentence : SENTENCE.split(paragraphs)) {
            if (IMPORTANT.matcher(sentence).find()) add(selected, sentence);
        }
        for (String paragraph : paragraphs.split("\\n\\s*\\n")) {
            String[] sentences = SENTENCE.split(paragraph.strip());
            if (sentences.length > 0) add(selected, sentences[0]);
        }
        return result(List.copyOf(selected.values()));
    }

    private static void add(LinkedHashMap<String, String> selected, String candidate) {
        if (selected.size() >= MAX_POINTS) return;
        String point = candidate.replaceAll("!\\[([^]]*)]\\([^)]*\\)", "$1")
            .replaceAll("\\[([^]]+)]\\([^)]*\\)", "$1")
            .replaceAll("[*_~\\x60#]", "")
            .replaceAll("\\s+", " ").strip().replaceAll("[。！？!?；;]+$", "");
        if (point.indexOf('\uFFFD') >= 0) return;
        int count = point.codePointCount(0, point.length());
        if (count < 4) return;
        long meaningful = point.codePoints().filter(Character::isLetterOrDigit).count();
        if (meaningful < 4 || meaningful * 2 < count) return;
        if (count > 120) point = point.substring(0, point.offsetByCodePoints(0, 120)).strip();
        selected.putIfAbsent(point.toLowerCase(Locale.ROOT), point);
    }

    private static ParseResult result(List<String> points) {
        return new ParseResult(points, "LOCAL_HEURISTIC",
            (points.isEmpty() ? ParseStatus.PROCESSING_FAILED : ParseStatus.AWAITING_CONFIRMATION).name());
    }
}
