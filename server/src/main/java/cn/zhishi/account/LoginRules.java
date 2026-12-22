package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.unauthenticated;

/**
 * 登录失败提示：账号不存在、密码错误或非 ACTIVE 状态统一返回账号或密码错误，避免账号枚举。
 */
public final class LoginRules {
    public static final String WRONG = "账号或密码错误";

    private LoginRules() {}

    public static void requireActive(boolean matches, boolean present, String status) {
        if (!matches || !present || !"ACTIVE".equals(status)) {
            throw unauthenticated("INVALID_CREDENTIALS", WRONG);
        }
    }
}
