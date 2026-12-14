package cn.zhishi.moderation;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SensitiveWordsTest {
    final SensitiveWords words=new SensitiveWords(List.of("刷单返现","返现群","buy exam answers"));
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
