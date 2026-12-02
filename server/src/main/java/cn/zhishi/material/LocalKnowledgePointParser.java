package cn.zhishi.material;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Deterministic suggestions from the material itself, always requiring human confirmation. */
@Component
public class LocalKnowledgePointParser implements KnowledgePointParser {
    private static final int MAX_POINTS = 15;
    private static final Pattern LINE_SPLIT = Pattern.compile("\\R");
    private static final Pattern PARAGRAPH_SPLIT = Pattern.compile("\\R[ \\t\\f]*\\R+");
    private static final Pattern PREFIX = Pattern.compile(
        "^\\s*(?:#{1,6}\\s+|(?:\\d+[.)]|[-*+])\\s+|(?:\\d+、|[（(]\\d+[)）]|[一二三四五六七八九十百]+[、.．]|•)\\s*)");
    private static final Pattern IMPORTANT = Pattern.compile(
        "是指|是一种|定义为|本质是|作用是|原理|区别|因为|因此|导致|相比|defined as|refers to|because|in contrast",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE = Pattern.compile("[。！？!?；;]|(?<=\\.)\\s+");
    private static final Pattern MD_DECORATION = Pattern.compile("[*_~\\x60#]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    @Override
    public ParseResult parse(String materialText) {
        if (materialText == null || materialText.isBlank()) return result(List.of());
        String text = stripFencedCode(materialText);
        var selected = new LinkedHashMap<String, String>();
        var prose = new ArrayList<String>();
        for (String line : LINE_SPLIT.split(text)) {
            Matcher matcher = PREFIX.matcher(line);
            if (matcher.find()) add(selected, line.substring(matcher.end()));
            else prose.add(line);
        }
        String paragraphs = String.join("\n", prose);
        for (String sentence : SENTENCE.split(paragraphs)) {
            if (IMPORTANT.matcher(sentence).find()) add(selected, sentence);
        }
        for (String paragraph : PARAGRAPH_SPLIT.split(paragraphs)) {
            String[] sentences = SENTENCE.split(paragraph.strip());
            if (sentences.length > 0) add(selected, sentences[0]);
        }
        return result(List.copyOf(selected.values()));
    }

    private static void add(LinkedHashMap<String, String> selected, String candidate) {
        if (selected.size() >= MAX_POINTS) return;
        String cleaned = stripMarkdownLinks(candidate);
        cleaned = MD_DECORATION.matcher(cleaned).replaceAll("");
        cleaned = trimTrailingPunctuation(WHITESPACE.matcher(cleaned).replaceAll(" ").strip());
        if (cleaned.indexOf('\uFFFD') >= 0) return;
        if (cleaned.codePointCount(0, cleaned.length()) > 120) {
            cleaned = trimTrailingPunctuation(cleaned.substring(0, cleaned.offsetByCodePoints(0, 120)).strip());
        }
        int count = cleaned.codePointCount(0, cleaned.length());
        if (count < 4) return;
        long meaningful = cleaned.codePoints().filter(Character::isLetterOrDigit).count();
        if (meaningful < 4 || meaningful * 2 < count) return;
        selected.putIfAbsent(cleaned.toLowerCase(Locale.ROOT), cleaned);
    }

    private static String stripFencedCode(String materialText) {
        var out = new StringBuilder(materialText.length());
        String fence = null;
        for (String line : LINE_SPLIT.split(materialText, -1)) {
            String trimmed = line.stripLeading();
            if (fence == null) {
                String marker = trimmed.startsWith("```") ? "```" : trimmed.startsWith("~~~") ? "~~~" : null;
                if (marker != null) {
                    if (trimmed.indexOf(marker, 3) < 0) fence = marker;
                    continue;
                }
                if (!out.isEmpty()) out.append('\n');
                out.append(line);
            } else if (trimmed.startsWith(fence)) {
                fence = null;
            }
        }
        return out.toString();
    }

    private static String stripMarkdownLinks(String text) {
        if (text.indexOf('[') < 0) return text;
        int n = text.length();
        var out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char ch = text.charAt(i);
            boolean image = ch == '!' && i + 1 < n && text.charAt(i + 1) == '[';
            if (image || ch == '[') {
                int open = image ? i + 1 : i;
                int close = open + 1;
                while (close < n) {
                    char c = text.charAt(close);
                    if (c == ']' || c == '[' || c == '\r' || c == '\n') break;
                    close++;
                }
                if (close < n && text.charAt(close) == ']' && close + 1 < n && text.charAt(close + 1) == '('
                        && (image || close > open + 1)) {
                    int endParen = close + 2;
                    while (endParen < n) {
                        char c = text.charAt(endParen);
                        if (c == ')' || c == '(' || c == '\r' || c == '\n') break;
                        endParen++;
                    }
                    if (endParen < n && text.charAt(endParen) == ')') {
                        out.append(text, open + 1, close);
                        i = endParen + 1;
                        continue;
                    }
                }
                int stop = (close < n && text.charAt(close) == '[' && close - 1 > open && text.charAt(close - 1) == '!')
                    ? close - 1
                    : Math.min(n, close + (close < n && text.charAt(close) == ']' ? 1 : 0));
                out.append(text, i, stop);
                i = stop;
            } else {
                out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    private static String trimTrailingPunctuation(String s) {
        int end = s.length();
        while (end > 0 && "。！？!?；;".indexOf(s.charAt(end - 1)) >= 0) end--;
        return end == s.length() ? s : s.substring(0, end);
    }

    private static ParseResult result(List<String> points) {
        return new ParseResult(points, "LOCAL_HEURISTIC",
            (points.isEmpty() ? ParseStatus.PROCESSING_FAILED : ParseStatus.AWAITING_CONFIRMATION).name());
    }
}
