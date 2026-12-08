package cn.zhishi.account;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccountProvisioningTest {
    @Test
    void onlyAdminCreatesTeachersAndBatchStudents() {
        assertTrue(AccountProvisioning.canCreateTeacher("ADMIN"));
        assertFalse(AccountProvisioning.canCreateTeacher("TEACHER"));
        assertTrue(AccountProvisioning.canBatchCreateStudents("ADMIN"));
        assertFalse(AccountProvisioning.canBatchCreateStudents("TEACHER"));
    }

    @Test
    void teacherMayCreateOneStudent() {
        assertTrue(AccountProvisioning.canCreateStudent("TEACHER"));
        assertTrue(AccountProvisioning.canCreateStudent("ADMIN"));
        assertFalse(AccountProvisioning.canCreateStudent("STUDENT"));
    }
}
