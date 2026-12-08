package cn.zhishi.account;

import cn.zhishi.common.ApiSupport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordRulesTest {
    @Test
    void acceptsStoryCharsetAndCiTeacherLength() {
        assertEquals("Ab1!xxxx", PasswordRules.require("Ab1!xxxx"));
        assertEquals(PasswordRules.DEFAULT, PasswordRules.require(PasswordRules.DEFAULT));
        assertEquals("Ci-Only-Teacher-Password7!", PasswordRules.require("Ci-Only-Teacher-Password7!"));
    }

    @Test
    void rejectsTooShortOrIllegalChars() {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.require("short"));
        assertEquals(400, error.status);
        assertEquals(PasswordRules.HINT, error.getMessage());
        assertEquals(400, assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.require("Abcdefg1#")).status);
    }

    @Test
    void chosenPasswordCannotBeTheDefault() {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.chosen(PasswordRules.DEFAULT));
        assertEquals(400, error.status);
    }
}
