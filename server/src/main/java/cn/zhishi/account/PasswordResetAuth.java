package cn.zhishi.account;

public final class PasswordResetAuth {
    private PasswordResetAuth() {}

    public static boolean canResetClassStudent(String actorRole) {
        return "ADMIN".equals(actorRole) || "TEACHER".equals(actorRole);
    }

    public static boolean canResetAnyAccount(String actorRole) {
        return "ADMIN".equals(actorRole);
    }

    public static boolean canToggleClassStudent(String actorRole) {
        return "ADMIN".equals(actorRole);
    }
}
