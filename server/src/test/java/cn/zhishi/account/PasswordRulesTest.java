package cn.zhishi.account;

import cn.zhishi.common.ApiSupport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordRulesTest {
    @Test
    void acceptsEightToTwentyFiveAllowedSymbols() {
        assertEquals("Ab1!xxxx", PasswordRules.require("Ab1!xxxx"));
        assertEquals("abcDEF12?", PasswordRules.require("abcDEF12?"));
        assertEquals("a".repeat(8), PasswordRules.require("a".repeat(8)));
        assertEquals("a".repeat(25), PasswordRules.require("a".repeat(25)));
        assertEquals("Pass12!?", PasswordRules.require("Pass12!?"));
        assertEquals("Pass12-+", PasswordRules.require("Pass12-+"));
        assertEquals("Pass12*/", PasswordRules.require("Pass12*/"));
        assertEquals("Pass12.^", PasswordRules.require("Pass12.^"));
    }

    @Test
    void rejectsTooShortTooLongOrIllegalChars() {
        assertHint("Abc1!");
        assertHint("a".repeat(7));
        assertHint("a".repeat(26));
        assertHint("Abcdefg1#");
        assertHint("Abcdefg1@");
        assertHint("Abcdefg1 ");
        assertHint("密码Abcdef1");
        assertEmpty("");
        assertEmpty(null);
    }

    private static void assertHint(String raw) {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.require(raw));
        assertEquals(400, error.status);
        assertEquals("VALIDATION_ERROR", error.code);
        assertEquals(PasswordRules.HINT, error.getMessage());
        assertEquals("password", error.details.get(0).get("field"));
        assertEquals(PasswordRules.HINT, error.details.get(0).get("reason"));
    }

    private static void assertEmpty(String raw) {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.require(raw));
        assertEquals(400, error.status);
        assertEquals("不能为空", error.details.get(0).get("reason"));
    }
}
