package cn.zhishi.account;

import cn.zhishi.classes.ClassScope;
import static cn.zhishi.account.AuthController.current;

public final class Security {
    private Security() {}

    public record Viewer(String id, String role) {
        public String cohort() { return ClassScope.currentClass(); }
    }

    public static Viewer viewer() {
        var user = current();
        return new Viewer(user.id(), user.role());
    }

    public static String digest(String token) {
        return Tokens.sha256(token);
    }
}
