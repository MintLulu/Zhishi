package cn.zhishi.account;

import cn.zhishi.common.ApiSupport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordRulesTest {
    @Test
    void acceptsEightToTwentyFiveAllowedSymbols() {
        assertEquals("Ab1!xxxx", PasswordRules.require("Ab1!xxxx"));
        assertEquals(PasswordRules.DEFAULT, PasswordRules.require(PasswordRules.DEFAULT));
        assertEquals("Pass12.^", PasswordRules.require("Pass12.^"));
    }

    @Test
    void rejectsIllegalRegisterPasswords() {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.require("short"));
        assertEquals(400, error.status);
        assertEquals(PasswordRules.HINT, error.getMessage());
    }

    @Test
    void chosenPasswordCannotBeTheDefault() {
        var error = assertThrows(ApiSupport.ApiProblem.class, () -> PasswordRules.chosen(PasswordRules.DEFAULT));
        assertEquals(400, error.status);
    }
}
