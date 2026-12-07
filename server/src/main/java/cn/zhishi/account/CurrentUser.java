package cn.zhishi.account;

public record CurrentUser(String id, String role, String status, boolean mustChangePassword) {
    public boolean student() { return "STUDENT".equals(role); }
    public boolean active() { return "ACTIVE".equals(status); }
}
