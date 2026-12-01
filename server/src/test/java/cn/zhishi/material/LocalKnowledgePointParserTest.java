package cn.zhishi.material;

import java.time.Duration;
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
        for(String text:new String[]{"", "  \n\t", "\uFFFD\uFFFD\uFFFD ??? ####", "a b c", "- 短"}) {
            var result=parser.parse(text);
            assertTrue(result.points().isEmpty(),text);
            assertEquals(ParseStatus.PROCESSING_FAILED.name(),result.status());
        }
    }
    @Test void linearTimeOnAdversarialInputs() {
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            assertTrue(parser.parse("- " + ";".repeat(80_000) + "x").points().isEmpty());
            assertTrue(parser.parse("- " + "![".repeat(40_000)).points().isEmpty());
            assertTrue(parser.parse("- " + "[!".repeat(40_000)).points().isEmpty());
            assertTrue(parser.parse("- " + "[a".repeat(40_000)).points().size() <= 1);
            assertTrue(parser.parse("\n" + " ".repeat(80_000) + "\n").points().isEmpty());
        });
    }
    @Test void preservesDecimalsNegativesAndRejectsGarbagePrefixAfterTruncation() {
        var numeric = parser.parse("3.14定义为圆周率。\n-10度是因为低温。");
        assertEquals(java.util.List.of("3.14定义为圆周率", "-10度是因为低温"), numeric.points());
        var truncatedGarbage = parser.parse("# " + "!".repeat(118) + "有效中文概念说明".repeat(5));
        assertTrue(truncatedGarbage.points().isEmpty());
        assertEquals(ParseStatus.PROCESSING_FAILED.name(), truncatedGarbage.status());
    }
    @Test void ignoresFencedCodeBlocks() {
        var result = parser.parse("```java\n# code comment\n- inside fence\n```\n~~~\n# tilde comment\n~~~\n# 真实知识点标题");
        assertEquals(java.util.List.of("真实知识点标题"), result.points());
    }
}
