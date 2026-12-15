package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.validation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;

public final class Tokens {
    private static final SecureRandom RANDOM = new SecureRandom();
    private Tokens() {}

    public static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String accountNorm(String account) {
        if (account == null) return "";
        return Normalizer.normalize(account, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
    }

    public static String requireAccount(String account) {
        String normalized = accountNorm(account);
        if (normalized.isEmpty()) throw validation("account", "不能为空");
        if (normalized.codePoints().anyMatch(cp -> cp < 0x20 || Character.isISOControl(cp) || cp == 0x7F)) {
            throw validation("account", "不能包含控制字符");
        }
        return normalized;
    }
}
