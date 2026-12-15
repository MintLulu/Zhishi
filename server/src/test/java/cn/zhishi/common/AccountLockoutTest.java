package cn.zhishi.common;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class AccountLockoutTest {
    @Test
    void eighthFailureLocksAccount() {
        AccountLockout lockout = new AccountLockout();
        String account = "student_lock";
        for (int i = 0; i < AccountLockout.MAX_FAILURES - 1; i++) {
            lockout.recordFailure(account);
            assertTrue(lockout.allow(account));
        }
        lockout.recordFailure(account);
        assertFalse(lockout.allow(account));
        lockout.clear(account);
        assertTrue(lockout.allow(account));
    }
}
