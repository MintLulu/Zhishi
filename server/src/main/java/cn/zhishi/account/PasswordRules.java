package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.validation;
import java.util.regex.Pattern;

public final class PasswordRules {
    public static final String HINT = "密码须为 8 至 25 位，只能含数字、大小写字母和 ! ? - + * / . ^";
    private static final Pattern ALLOWED = Pattern.compile("^[0-9A-Za-z!?+\\-*/.^]{8,25}$");

    private PasswordRules() {}

    public static String require(String raw) {
        if (raw == null || raw.isEmpty()) throw validation("password", "不能为空");
        if (!ALLOWED.matcher(raw).matches()) throw validation("password", HINT);
        return raw;
    }
}
