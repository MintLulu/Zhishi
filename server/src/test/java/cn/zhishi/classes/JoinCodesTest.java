package cn.zhishi.classes;

import static org.junit.jupiter.api.Assertions.*;
import cn.zhishi.common.ApiSupport.ApiProblem;
import org.junit.jupiter.api.Test;

class JoinCodesTest {
    @Test
    void generateUsesSafeAlphabet() {
        String code = JoinCodes.generate();
        assertEquals(8, code.length());
        for (int i = 0; i < code.length(); i++) {
            assertTrue(JoinCodes.ALPHABET.indexOf(code.charAt(i)) >= 0, code);
        }
    }

    @Test
    void customRejectsAmbiguousAndShortCodes() {
        assertEquals("AB23CD", JoinCodes.custom(" ab23cd "));
        assertThrows(ApiProblem.class, () -> JoinCodes.custom("ABC"));
        assertThrows(ApiProblem.class, () -> JoinCodes.custom("ABCDEF0"));
        assertThrows(ApiProblem.class, () -> JoinCodes.custom("ABCDEFG!"));
    }

    @Test
    void lookupKeepsLegacyCodesForJoin() {
        assertEquals("OLD1", JoinCodes.lookup(" old1 "));
    }
}
