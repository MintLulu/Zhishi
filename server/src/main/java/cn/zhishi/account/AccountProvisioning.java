package cn.zhishi.account;

public final class AccountProvisioning {
    private AccountProvisioning() {}

    public static boolean canCreateTeacher(String role) {
        return "ADMIN".equals(role);
    }

    public static boolean canBatchCreateStudents(String role) {
        return "ADMIN".equals(role);
    }

    public static boolean canCreateStudent(String role) {
        return "ADMIN".equals(role) || "TEACHER".equals(role);
    }
}
