package cn.zhishi.account;

import cn.zhishi.common.ApiSupport.ApiProblem;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 新密码统一规则：至少 8 个字符、UTF-8 最多 72 字节，
 * 只允许数字、大小写字母和 ! ? - + * / . ^，且不能使用默认密码。
 */
public final class PasswordRules {
    public static final String DEFAULT = "12345678";
    private static final Pattern ALLOWED = Pattern.compile("^[0-9A-Za-z!?+\\-*/.^]+$");

    private PasswordRules() {}

    public static String require(String raw) {
        return require(raw, "password");
    }

    public static String require(String raw, String field) {
        String label = "newPassword".equals(field) ? "新密码" : "密码";
        if (raw == null || raw.isEmpty()) throw problem(field, label + "不能为空", "不能为空");
        if (raw.length() < 8) throw problem(field, label + "至少 8 个字符", "至少 8 个字符");
        if (raw.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw problem(field, label + " UTF-8 编码最多 72 字节", "UTF-8 编码最多 72 字节");
        }
        if (!ALLOWED.matcher(raw).matches()) {
            throw problem(field, label + "只能包含数字、大小写字母和 ! ? - + * / . ^",
                "只能包含数字、大小写字母和 ! ? - + * / . ^");
        }
        return raw;
    }

    public static String chosen(String raw) {
        return chosen(raw, "newPassword");
    }

    public static String chosen(String raw, String field) {
        String value = require(raw, field);
        if (DEFAULT.equals(value)) {
            throw problem(field, "新密码不能与默认密码 12345678 相同", "不能与默认密码 12345678 相同");
        }
        return value;
    }

    private static ApiProblem problem(String field, String message, String reason) {
        return new ApiProblem(400, "VALIDATION_ERROR", message,
            List.of(Map.of("field", field, "reason", reason)));
    }
}
