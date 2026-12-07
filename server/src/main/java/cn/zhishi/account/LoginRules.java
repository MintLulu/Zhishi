package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.unauthenticated;

public final class LoginRules {
    public static final String WRONG = "账号或密码错误";
    public static final String DISABLED = "账号已停用，无法登录";

    private LoginRules() {}

    public static void requireActive(boolean matches, boolean present, String status) {
        if (!matches || !present) throw unauthenticated("INVALID_CREDENTIALS", WRONG);
        if (!"ACTIVE".equals(status)) throw unauthenticated("ACCOUNT_DISABLED", DISABLED);
    }
}
