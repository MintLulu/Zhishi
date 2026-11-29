package cn.zhishi.learning;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class ExpressionAnalysis {
    public record Signal(String kind, boolean detected) {}
    public record Keyword(String word, String use) {}
    public record Result(List<Signal> structure, List<Keyword> keywords) {}

    private static final String DETAIL = "[\\s\\p{P}]*[\\p{L}\\p{N}][^。！？!?；;\\n]{2,}";
    private static final Pattern DEFINITION = Pattern.compile(
        "(?:^|[，,:：\\s])(?!(?:因为|由于|所以|这是|那是|为了))"
        + "[\\p{L}\\p{N}]{1,20}?(?:是指|指的是|是一种|定义为|意味着|本质是|就是|是)" + DETAIL
    );
    private static final Pattern REASON = withDetail("因为|所以|由于|从而|导致|首先|然后|接着|最后|依赖于|为了");
    private static final Pattern EXAMPLE = withDetail("例如|比如|举例来说|举个例子|实际中|举一个例子");
    private static final Pattern EXPANSION = withDetail("是指|是一种|指的是|定义为|就是|也就是|因为|所以|例如|比如|作用是|用来|用于|可用于");
    private static final Pattern BOUNDARY = Pattern.compile("[。！？!?；;\\n]+|(?<![0-9])\\.(?![0-9])");

    private static Pattern withDetail(String markers) {
        return Pattern.compile("(?:" + markers + ")" + DETAIL);
    }

    public Result analyze(String text, List<String> words) {
        String normalized = normalize(text);
        List<String> sentences = List.of(BOUNDARY.split(normalized));
        List<Signal> signals = List.of(
            signal("DEFINITION", DEFINITION, sentences),
            signal("REASON", REASON, sentences),
            signal("EXAMPLE", EXAMPLE, sentences)
        );
        List<Keyword> keywords = new ArrayList<>();
        for (String word : words) {
            if (!word.isBlank()) keywords.add(new Keyword(word, usage(sentences, word)));
        }
        return new Result(signals, List.copyOf(keywords));
    }

    private static Signal signal(String kind, Pattern pattern, List<String> sentences) {
        return new Signal(kind, sentences.stream().anyMatch(sentence -> pattern.matcher(sentence).find()));
    }

    private static String usage(List<String> sentences, String word) {
        String term = normalize(word);
        boolean startsLatin = term.matches("(?s)^[a-z0-9_].*");
        boolean endsLatin = term.matches("(?s).*[a-z0-9_]$");
        Pattern literal = Pattern.compile((startsLatin ? "(?<![a-z0-9_])" : "") + Pattern.quote(term)
            + (endsLatin ? "(?![a-z0-9_])" : ""));
        boolean mentioned = false;
        for (String sentence : sentences) {
            var match = literal.matcher(sentence);
            while (match.find()) {
                mentioned = true;
                int from = Math.max(0, match.start() - 16);
                int to = Math.min(sentence.length(), match.end() + 36);
                String nearby = sentence.substring(from, match.start()) + sentence.substring(match.end(), to);
                if (EXPANSION.matcher(nearby).find() || DEFINITION.matcher(sentence.substring(match.start(), to)).find())
                    return "EXPANSION_CUE";
            }
        }
        return mentioned ? "MENTIONED" : "NOT_FOUND";
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
}
