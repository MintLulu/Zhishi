package cn.zhishi.account;

public record CurrentUser(String id, String role, String status) {
    public boolean student() { return "STUDENT".equals(role); }
    public boolean active() { return "ACTIVE".equals(status); }
}
