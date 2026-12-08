package cn.zhishi.account;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PasswordResetAuthTest {
    @Test
    void uniqueAdminCanResetAnyone() {
        assertTrue(PasswordResetAuth.canResetAnyAccount("ADMIN"));
        assertFalse(PasswordResetAuth.canResetAnyAccount("TEACHER"));
        assertFalse(PasswordResetAuth.canResetAnyAccount("STUDENT"));
    }

    @Test
    void teacherAndAdminCanResetClassStudents() {
        assertTrue(PasswordResetAuth.canResetClassStudent("TEACHER"));
        assertTrue(PasswordResetAuth.canResetClassStudent("ADMIN"));
        assertFalse(PasswordResetAuth.canResetClassStudent("STUDENT"));
    }
}
