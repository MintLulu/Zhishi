package cn.zhishi.material;

import java.util.List;

/** Adapter boundary for optional automatic knowledge-point extraction. */
public interface KnowledgePointParser {
    ParseResult parse(String materialText);

    record ParseResult(List<String> points, String provider, String status) {
        public ParseResult {
            points = List.copyOf(points);
        }
    }
}
