package cn.zhishi.classes;

import static cn.zhishi.common.ApiSupport.validation;
import java.security.SecureRandom;
import java.util.Locale;

public final class JoinCodes {
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private JoinCodes() {}

    public static String generate() {
        char[] chars = new char[8];
        for (int i = 0; i < chars.length; i++) chars[i] = ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length()));
        return new String(chars);
    }

    public static String lookup(String raw) {
        return raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
    }

    public static String custom(String raw) {
        String code = lookup(raw);
        if (code.length() < 6 || code.length() > 32) throw validation("joinCode", "须为6到32位大写字母或数字");
        for (int i = 0; i < code.length(); i++) {
            if (ALPHABET.indexOf(code.charAt(i)) < 0) throw validation("joinCode", "只能使用不含易混字符的大写字母和数字");
        }
        return code;
    }
}
