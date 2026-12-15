package cn.zhishi.account;

public record CurrentUser(String id, String role, String status, boolean mustChangePassword, String sessionId) {
    public CurrentUser(String id, String role, String status, boolean mustChangePassword) {
        this(id, role, status, mustChangePassword, null);
    }
    public boolean student() { return "STUDENT".equals(role); }
    public boolean active() { return "ACTIVE".equals(status); }
}
