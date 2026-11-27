package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import org.junit.jupiter.api.Test;

class TokensTest {
    @Test
    void accountNormTrimsAndLowercases() {
        assertEquals("student@example.com", Tokens.accountNorm("  Student@Example.com "));
    }

    @Test
    void sha256IsStableAndNotPlaintext() {
        String hash = Tokens.sha256("DEMO-JOIN-2026");
        assertEquals(64, hash.length());
        assertNotEquals("DEMO-JOIN-2026", hash);
        assertEquals(hash, Tokens.sha256("DEMO-JOIN-2026"));
    }
}
