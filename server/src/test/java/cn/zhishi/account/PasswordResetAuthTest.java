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

    @Test
    void onlySuperAdminCanToggleClassStudents() {
        assertTrue(PasswordResetAuth.canToggleClassStudent("ADMIN"));
        assertFalse(PasswordResetAuth.canToggleClassStudent("TEACHER"));
        assertFalse(PasswordResetAuth.canToggleClassStudent("STUDENT"));
    }
}
