package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class InitialCredentialsTest {
    @Test
    void generateMeetsPasswordShape() {
        for (int i = 0; i < 20; i++) {
            String token = InitialCredentials.generate();
            assertEquals(12, token.length());
            assertTrue(token.chars().anyMatch(Character::isDigit), token);
            assertTrue(token.chars().anyMatch(Character::isLetter), token);
            assertDoesNotThrow(() -> PasswordRules.chosen(token, "newPassword"));
        }
    }
}
