package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;

import cn.zhishi.common.ApiSupport.ApiProblem;
import org.junit.jupiter.api.Test;

class PasswordRulesTest {
    @Test
    void acceptsEightCharactersAndPunctuationSet() {
        assertEquals("Abcd1234", PasswordRules.chosen("Abcd1234"));
        assertEquals("A!?-+*/.^a", PasswordRules.chosen("A!?-+*/.^a"));
    }

    @Test
    void acceptsExactly72AsciiBytes() {
        String value = "A".repeat(72);
        assertEquals(value, PasswordRules.require(value));
    }

    @Test
    void rejectsTooShortWithSpecificReason() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> PasswordRules.chosen("Abc1234"));
        assertEquals(400, problem.status);
        assertEquals("VALIDATION_ERROR", problem.code);
        assertTrue(problem.getMessage().contains("至少 8 个字符"), problem.getMessage());
        assertEquals("newPassword", problem.details.get(0).get("field"));
    }

    @Test
    void rejectsMoreThan72Utf8Bytes() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> PasswordRules.require("A".repeat(73)));
        assertTrue(problem.getMessage().contains("72 字节"), problem.getMessage());
    }

    @Test
    void rejectsCharactersOutsideAllowedSet() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> PasswordRules.require("Abcd 1234"));
        assertTrue(problem.getMessage().contains("只能包含"), problem.getMessage());
        ApiProblem chinese = assertThrows(ApiProblem.class, () -> PasswordRules.require("密码密码密码密码"));
        assertTrue(chinese.getMessage().contains("只能包含"), chinese.getMessage());
    }

    @Test
    void rejectsDefaultPasswordForNewPassword() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> PasswordRules.chosen("12345678"));
        assertTrue(problem.getMessage().contains("默认密码 12345678"), problem.getMessage());
        assertEquals("不能与默认密码 12345678 相同", problem.details.get(0).get("reason"));
    }

    @Test
    void changePasswordFieldGetsNewPasswordLabel() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> PasswordRules.chosen("short", "newPassword"));
        assertTrue(problem.getMessage().startsWith("新密码"), problem.getMessage());
        assertEquals("newPassword", problem.details.get(0).get("field"));
    }
}
