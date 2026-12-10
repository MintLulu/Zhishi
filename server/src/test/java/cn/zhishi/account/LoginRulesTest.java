package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;

import cn.zhishi.common.ApiSupport.ApiProblem;
import org.junit.jupiter.api.Test;

class LoginRulesTest {
    @Test
    void activeAccountWithCorrectPasswordPasses() {
        assertDoesNotThrow(() -> LoginRules.requireActive(true, true, "ACTIVE"));
    }

    @Test
    void wrongPasswordAndUnknownAccountLookTheSame() {
        ApiProblem wrong = assertThrows(ApiProblem.class,
            () -> LoginRules.requireActive(false, true, "ACTIVE"));
        ApiProblem missing = assertThrows(ApiProblem.class,
            () -> LoginRules.requireActive(false, false, ""));
        assertEquals("INVALID_CREDENTIALS", wrong.code);
        assertEquals("INVALID_CREDENTIALS", missing.code);
        assertEquals("账号或密码错误", wrong.getMessage());
        assertEquals("账号或密码错误", missing.getMessage());
    }

    @Test
    void disabledAccountWithCorrectPasswordExplainsWhy() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> LoginRules.requireActive(true, true, "DISABLED"));
        assertEquals(401, problem.status);
        assertEquals("ACCOUNT_DISABLED", problem.code);
        assertEquals("账号已停用，无法登录", problem.getMessage());
    }

    @Test
    void disabledAccountWithWrongPasswordStillHidesStatus() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> LoginRules.requireActive(false, true, "DISABLED"));
        assertEquals("INVALID_CREDENTIALS", problem.code);
    }

    @Test
    void deletedOrUnknownStatusIsTreatedAsInvalidCredentials() {
        assertEquals("INVALID_CREDENTIALS", assertThrows(ApiProblem.class,
            () -> LoginRules.requireActive(true, true, "DELETED")).code);
        assertEquals("INVALID_CREDENTIALS", assertThrows(ApiProblem.class,
            () -> LoginRules.requireActive(true, true, "PENDING")).code);
    }
}
