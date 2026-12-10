package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.unauthenticated;

/**
 * 登录失败提示：只有“账号存在、密码正确且被停用”时才暴露停用状态，
 * 其余情况统一按账号或密码错误处理，避免账号枚举。
 */
public final class LoginRules {
    public static final String WRONG = "账号或密码错误";
    public static final String DISABLED = "账号已停用，无法登录";

    private LoginRules() {}

    public static void requireActive(boolean matches, boolean present, String status) {
        if (!matches || !present || "DELETED".equals(status)) {
            throw unauthenticated("INVALID_CREDENTIALS", WRONG);
        }
        if ("DISABLED".equals(status)) {
            throw unauthenticated("ACCOUNT_DISABLED", DISABLED);
        }
        if (!"ACTIVE".equals(status)) {
            throw unauthenticated("INVALID_CREDENTIALS", WRONG);
        }
    }
}
