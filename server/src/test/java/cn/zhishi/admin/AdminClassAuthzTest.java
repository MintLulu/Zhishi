package cn.zhishi.admin;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdminClassAuthzTest {

    @Test
    void pureResetJoinCodeRequestIsResetOnly() {
        assertTrue(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true)));
        var withReason=new HashMap<String,Object>();
        withReason.put("resetJoinCode", true);
        withReason.put("reason", "入班码泄露，立即轮换");
        assertTrue(Admin.isResetOnlyRequest(withReason));
    }

    @Test
    void mixedRequestsAreNotResetOnlySoTheyStaySuperAdminOnly() {
        // 防止普通管理员借 resetJoinCode:true 夹带其他变更（提权风险）：任一附加变更都回落到超管权限
        assertFalse(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "name", "新班级名")));
        assertFalse(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "joinCode", "MYCODE99")));
        assertFalse(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "status", "DISABLED")));
        assertFalse(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "name", "新名", "status", "DISABLED")));
    }

    @Test
    void falsyOrMissingResetFlagIsNotResetOnly() {
        assertFalse(Admin.isResetOnlyRequest(Map.of()));
        assertFalse(Admin.isResetOnlyRequest(Map.of("resetJoinCode", false)));
        assertFalse(Admin.isResetOnlyRequest(Map.of("resetJoinCode", "true")));
    }

    @Test
    void blankFieldsStillCountAsResetOnly() {
        // 空白值在 updateClass 中不会产生任何变更，与现有守卫语义保持一致
        assertTrue(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "name", "  ")));
        assertTrue(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "joinCode", "")));
        assertTrue(Admin.isResetOnlyRequest(Map.of("resetJoinCode", true, "status", "")));
    }
}
