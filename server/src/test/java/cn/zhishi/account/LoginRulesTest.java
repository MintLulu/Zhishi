package cn.zhishi.account;

import cn.zhishi.common.ApiSupport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoginRulesTest {
    @Test
    void wrongPasswordDoesNotRevealDisabledStatus() {
        var error = assertThrows(ApiSupport.ApiProblem.class,
            () -> LoginRules.requireActive(false, true, "DISABLED"));
        assertEquals(401, error.status);
        assertEquals("INVALID_CREDENTIALS", error.code);
        assertEquals(LoginRules.WRONG, error.getMessage());
    }

    @Test
    void missingAccountLooksLikeWrongPassword() {
        var error = assertThrows(ApiSupport.ApiProblem.class,
            () -> LoginRules.requireActive(false, false, ""));
        assertEquals("INVALID_CREDENTIALS", error.code);
        assertEquals(LoginRules.WRONG, error.getMessage());
    }

    @Test
    void matchingPasswordOnDisabledAccountIsObvious() {
        var error = assertThrows(ApiSupport.ApiProblem.class,
            () -> LoginRules.requireActive(true, true, "DISABLED"));
        assertEquals(401, error.status);
        assertEquals("ACCOUNT_DISABLED", error.code);
        assertEquals(LoginRules.DISABLED, error.getMessage());
    }

    @Test
    void activeMatchingPasswordPasses() {
        assertDoesNotThrow(() -> LoginRules.requireActive(true, true, "ACTIVE"));
    }
}
