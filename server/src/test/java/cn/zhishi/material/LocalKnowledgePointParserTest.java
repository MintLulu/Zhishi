package cn.zhishi.material;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalKnowledgePointParserTest {
    private final KnowledgePointParser parser = new LocalKnowledgePointParser();
    @Test void headingsListsAndPriority() {
        var result = parser.parse("普通段落的主题句。\n\n# **缓存原理**\n1. 数据复用\n一、空间换时间\n(1) 命中率分析\n- Cache Basics\n• cache basics");
        assertEquals(java.util.List.of("缓存原理", "数据复用", "空间换时间", "命中率分析", "Cache Basics", "普通段落的主题句"), result.points());
        assertEquals(ParseStatus.AWAITING_CONFIRMATION.name(), result.status());
    }
    @Test void definitionsBeforeProse() {
        var result = parser.parse("开头只是普通介绍。\n\n缓存是指临时保存数据。命中率原理决定效率。其作用是减少访问成本。");
        assertEquals("缓存是指临时保存数据", result.points().getFirst());
        assertTrue(result.points().size() >= 3);
    }
    @Test void paragraphsAndLengths() {
        var result=parser.parse("第一段落主题句。后续说明。\n\n第二段落主题句。\n\n第三段落主题句。");
        assertEquals(3,result.points().size());
        var longText=parser.parse("# "+"长".repeat(200));
        assertTrue(longText.points().stream().allMatch(p->p.length()>=4&&p.length()<=120));
    }
    @Test void upperBoundAndDeduplication() {
        var text=new StringBuilder();
        for(int i=0;i<100;i++) text.append("- 核心知识条目").append(i).append('\n');
        assertEquals(15,parser.parse(text.toString()).points().size());
        assertEquals(1,parser.parse("# Cache basics\n- CACHE BASICS").points().size());
    }
    @Test void emptyAndGarbageFailWithoutInventingPoints() {
        for(String text:new String[]{"", "  \n\t", "��� ??? ####", "a b c", "- 短"}) {
            var result=parser.parse(text);
            assertTrue(result.points().isEmpty(),text);
            assertEquals(ParseStatus.PROCESSING_FAILED.name(),result.status());
        }
    }
}
