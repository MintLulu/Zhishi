package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.validation;
import cn.zhishi.common.ApiSupport.ApiProblem;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class PasswordRules {
    public static final String DEFAULT = "12345678";
    public static final String HINT = "密码至少 8 个字符、UTF-8 最多 72 字节，只能含数字、大小写字母和 ! ? - + * / . ^";
    private static final Pattern ALLOWED = Pattern.compile("^[0-9A-Za-z!?+\\-*/.^]+$");

    private PasswordRules() {}

    public static String require(String raw) {
        if (raw == null || raw.isEmpty()) throw validation("password", "不能为空");
        int bytes = raw.getBytes(StandardCharsets.UTF_8).length;
        if (raw.length() < 8 || bytes > 72 || !ALLOWED.matcher(raw).matches()) {
            throw new ApiProblem(400, "VALIDATION_ERROR", HINT,
                List.of(Map.of("field", "password", "reason", HINT)));
        }
        return raw;
    }

    public static String chosen(String raw) {
        String value = require(raw);
        if (DEFAULT.equals(value)) throw validation("password", "新密码不能与默认密码 12345678 相同");
        return value;
    }
}
