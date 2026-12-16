package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.ok;
import static cn.zhishi.common.ApiSupport.unauthenticated;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private final AuthService auth;
    public AuthController(AuthService auth) { this.auth = auth; }

    public static CurrentUser current() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        Object principal = authentication == null ? null : authentication.getPrincipal();
        if (principal instanceof CurrentUser user) return user;
        throw unauthenticated("UNAUTHENTICATED", "请先登录");
    }

    @PostMapping("/auth/register")
    public ResponseEntity<?> register(@RequestBody Map<String, Object> input) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ok(auth.register(input)));
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody Map<String, Object> input) {
        return ok(auth.login(input));
    }

    @PostMapping("/auth/password-setup")
    public Map<String, Object> passwordSetup(@RequestBody Map<String, Object> input) {
        return ok(auth.completeSetup(input));
    }

    @PostMapping("/auth/refresh")
    public Map<String, Object> refresh(@RequestBody Map<String, Object> input) {
        return ok(auth.refresh(input));
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(@RequestHeader(value = "Authorization", defaultValue = "") String header) {
        if (header.regionMatches(true, 0, "Bearer ", 0, 7)) auth.logout(header.substring(7).strip());
        return ok(Map.of());
    }

    @GetMapping("/users/me")
    public Map<String, Object> me() {
        return ok(auth.me(current().id()));
    }
}
