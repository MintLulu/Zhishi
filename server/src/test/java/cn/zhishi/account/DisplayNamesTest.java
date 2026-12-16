package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;
import cn.zhishi.common.ApiSupport.ApiProblem;
import org.junit.jupiter.api.Test;

class DisplayNamesTest {
    @Test
    void studentsCannotUseReservedName() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> DisplayNames.require("超级管理员", "STUDENT"));
        assertEquals(400, problem.status);
    }

    @Test
    void superAdminNicknameIsLocked() {
        assertEquals("超级管理员", DisplayNames.require("超级管理员", "ADMIN"));
        ApiProblem problem = assertThrows(ApiProblem.class, () -> DisplayNames.require("别的名字", "ADMIN"));
        assertEquals(403, problem.status);
    }
}
