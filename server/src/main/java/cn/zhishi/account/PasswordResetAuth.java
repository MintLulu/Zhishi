package cn.zhishi.account;

public final class PasswordResetAuth {
    private PasswordResetAuth() {}

    public static boolean canResetClassStudent(String actorRole) {
        return "ADMIN".equals(actorRole) || "TEACHER".equals(actorRole) || "SUPER_ADMIN".equals(actorRole);
    }

    public static boolean canResetAnyAccount(String actorRole) {
        return "ADMIN".equals(actorRole) || "SUPER_ADMIN".equals(actorRole);
    }
}
