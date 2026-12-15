package cn.zhishi.account;

import java.security.SecureRandom;

public final class InitialCredentials {
    static final int LENGTH = 12;
    private static final char[] ALPHABET =
        "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!?+-".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private InitialCredentials() {}

    public static String generate() {
        char[] chars = new char[LENGTH];
        boolean digit = false;
        boolean letter = false;
        for (int i = 0; i < LENGTH; i++) {
            char c = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
            chars[i] = c;
            if (Character.isDigit(c)) digit = true;
            else if (Character.isLetter(c)) letter = true;
        }
        if (!digit) chars[0] = '2';
        if (!letter) chars[1] = 'A';
        return new String(chars);
    }
}
