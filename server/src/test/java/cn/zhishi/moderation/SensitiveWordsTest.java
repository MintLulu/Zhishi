package cn.zhishi.moderation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SensitiveWordsTest {
    final SensitiveWords words=new SensitiveWords(List.of("刷单返现","返现群","buy exam answers"));
    private static final SensitiveWords deployed=load();
    private static SensitiveWords load() {
        try { return new SensitiveWords(new ClassPathResource("moderation.txt")); }
        catch(java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
    }

    @ParameterizedTest
    @ValueSource(strings={"刷单返现","SHUA DAN FAN XIAN","shuā dān fǎn xiàn","刷单fan xian",
        "shua-dan返现","代考 bao guo","dài kǎo 包过","dai.kao.bao.guo","出售考试答案",
        "出售kao shi da an","chu shou考试答案","chu shou kao shi da an","加群领答案",
        "jia qun ling da an","加群ling da an","jia qun领答案","si quan jia","死全家",
        "Ｂｕｙ\nExam Answers","guaranteed exam pass","加群\u200B领答案"})
    void maskOnlyMatchedSpan(String phrase) {
        assertEquals("😀课堂***。",deployed.mask("😀课堂"+phrase+"。"));
    }

    @ParameterizedTest
    @ValueSource(strings={"考试答案解析","加群讨论课后习题","请勿代考","返现规则案例分析",
        "如何识别刷单骗局","代数考试包涵哪些知识点","考试答题方法","讲解 SQL 注入防护",
        "拼音练习 dài kǎo","Buy a textbook","Exam answers for review","加群领取课件",
        "计算机网络 Computer Network","软件工程：测试与验收","复习资料已经整理好了"})
    void keepOrdinaryCourseDiscussion(String text) {
        assertEquals(text,deployed.mask(text));
    }

    @Test void doNotExemptAnEntireEducationalPost() {
        assertEquals("安全教育。***，***",deployed.mask("安全教育。代考包过，jiā qún 领答案"));
    }

    @Test void overlappingUnicodeSpans() {
        assertEquals("😀***！",words.mask("😀刷-单​返 现群！"));
        assertEquals("***",words.mask("ＢＵＹ exam.Answers"));
        assertEquals("讨论考试答案",words.mask("讨论考试答案"));
    }
    @Test void flagIsPerWrite() {
        var batch=words.new Batch();
        batch.apply("刷单返现");
        assertEquals(true,batch.result(Map.of()).get("filtered"));
        assertTrue(words.new Batch().result(Map.of()).isEmpty());
    }
    @Test void rejectEmptyDictionary() {
        assertThrows(IllegalArgumentException.class,()->new SensitiveWords(List.of("# ignored")));
    }
}
