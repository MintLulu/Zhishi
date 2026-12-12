package cn.zhishi.account;

import static cn.zhishi.common.ApiSupport.*;
import static cn.zhishi.core.Api.bad;
import cn.zhishi.common.Store;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {
    private static final Set<String> FORBIDDEN = Set.of("role", "status", "userId", "passwordHash");
    private final Store db;
    private final PasswordEncoder passwords;
    private final TransactionTemplate tx;
    private final String dummy;
    private final int accessMinutes;
    private final int refreshDays;

    public AuthService(Store db, PasswordEncoder passwords, TransactionTemplate tx,
                       @Value("${app.access-token-minutes:15}") int accessMinutes,
                       @Value("${app.refresh-token-days:7}") int refreshDays) {
        this.db = db;
        this.passwords = passwords;
        this.tx = tx;
        this.dummy = passwords.encode(UUID.randomUUID().toString());
        this.accessMinutes = accessMinutes;
        this.refreshDays = refreshDays;
    }

    @Transactional
    public Map<String, Object> register(Map<String, Object> input) {
        for (String key : input.keySet()) {
            if (FORBIDDEN.contains(key)) throw validation(key, "注册不能指定服务端管理字段");
        }
        String account = text(input, "account", 254, true);
        String displayName = text(input, "displayName", 80, true);
        String password = PasswordRules.chosen(raw(input, "password"), "password");
        String id = UUID.randomUUID().toString();
        try {
            db.run("INSERT INTO app_user(id,account_norm,display_name,password_hash,role,status) VALUES(?,?,?,?, 'STUDENT','ACTIVE')",
                id, Tokens.accountNorm(account), displayName, passwords.encode(password));
        } catch (DataIntegrityViolationException e) {
            throw conflict("ACCOUNT_EXISTS", "账号已存在");
        }
        return issue(id);
    }

    public Map<String, Object> login(Map<String, Object> input) {
        String account = Tokens.accountNorm(text(input, "account", 254, true));
        String password = raw(input, "password");
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72) {
            throw validation("password","UTF-8 编码最多 72 字节");
        }
        var row = db.find("SELECT id,password_hash,status FROM app_user WHERE account_norm=?", account);
        boolean matches = passwords.matches(password, row.map(r -> "" + r.get("password_hash")).orElse(dummy));
        LoginRules.requireActive(matches, row.isPresent(),
            row.map(r -> "" + r.get("status")).orElse(""));
        String userId = "" + row.get().get("id");
        return tx.execute(status -> {
            var active = db.find("SELECT id,status,password_hash FROM app_user WHERE id=? FOR UPDATE", userId);
            if (active.isPresent() && !row.get().get("password_hash").equals(active.get().get("password_hash")))
                throw unauthenticated("TOKEN_EXPIRED", "账号信息已更新，请重新登录");
            LoginRules.requireActive(true, active.isPresent(),
                active.map(r -> "" + r.get("status")).orElse(""));
            return issue(userId);
        });
    }

    @Transactional
    public Map<String, Object> refresh(Map<String, Object> input) {
        String refresh = raw(input, "refreshToken");
        // Serialize refresh with password changes and revocation of other sessions.
        // Recheck the refresh token after acquiring the user lock: an old token
        // must never create a new session after a concurrent revocation commits.
        var candidate = db.find("SELECT user_id FROM auth_session WHERE refresh_digest=?", Tokens.sha256(refresh));
        if (candidate.isEmpty()) throw unauthenticated("TOKEN_EXPIRED", "刷新令牌无效或已过期");
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE", candidate.get().get("user_id"));
        var row = db.find("""
            SELECT s.id,s.user_id FROM auth_session s JOIN app_user u ON u.id=s.user_id
            WHERE s.refresh_digest=? AND u.status='ACTIVE' AND s.revoked=FALSE AND s.refresh_expires>CURRENT_TIMESTAMP(3) FOR UPDATE
            """, Tokens.sha256(refresh));
        if (row.isEmpty()) throw unauthenticated("TOKEN_EXPIRED", "刷新令牌无效或已过期");
        db.run("UPDATE auth_session SET revoked=TRUE WHERE id=?", row.get().get("id"));
        return issue("" + row.get().get("user_id"));
    }

    @Transactional
    public void logout(String accessToken) {
        db.run("UPDATE auth_session SET revoked=TRUE WHERE access_digest=? AND revoked=FALSE",
            Tokens.sha256(accessToken));
    }

    public Map<String, Object> me(String userId) {
        var row = db.require("SELECT id,account_norm,display_name,role,status,must_change_password FROM app_user WHERE id=?", userId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", row.get("id"));
        data.put("account", row.get("account_norm"));
        data.put("displayName", row.get("display_name"));
        data.put("role", row.get("role"));
        data.put("status", row.get("status"));
        data.put("mustChangePassword", Boolean.TRUE.equals(row.get("must_change_password")));
        return data;
    }

    public Optional<CurrentUser> authenticate(String accessToken) {
        return db.find("""
            SELECT u.id,u.role,u.status,u.must_change_password,s.id AS session_id FROM app_user u
            JOIN auth_session s ON s.user_id=u.id
            WHERE s.access_digest=? AND u.status='ACTIVE' AND s.revoked=FALSE AND s.access_expires>CURRENT_TIMESTAMP(3)
            """, Tokens.sha256(accessToken)).map(row ->
            new CurrentUser("" + row.get("id"), "" + row.get("role"), "" + row.get("status"),
                Store.bool(row.get("must_change_password")), (String) row.get("session_id")));
    }

    public Map<String,Object> changePassword(String userId, Map<String,Object> input) {
        String old=input.containsKey("oldPassword") ? raw(input,"oldPassword") : "";
        if (old.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72) {
            throw validation("oldPassword","UTF-8 编码最多 72 字节");
        }
        var user=db.require("SELECT password_hash,status,role,must_change_password FROM app_user WHERE id=?",userId);
        String currentHash=(String)user.get("password_hash");
        // 先校验原密码，再校验新密码格式与两次一致：错误提示优先级与用户感知一致（原密码错误最优先）
        boolean forcedDefaultChange = old.isEmpty() && Store.bool(user.get("must_change_password"))
            && Set.of("TEACHER", "ADMIN").contains(user.get("role"))
            && passwords.matches(PasswordRules.DEFAULT, currentHash);
        if (!"ACTIVE".equals(user.get("status")) || (!forcedDefaultChange && !passwords.matches(old,currentHash))) {
            throw unauthenticated("WRONG_OLD_PASSWORD","原密码错误");
        }
        String newPassword=PasswordRules.chosen(raw(input,"newPassword"), "newPassword");
        if (input.get("confirmPassword") instanceof String confirm && !newPassword.equals(confirm)) {
            throw bad("两次输入的新密码不一致");
        }
        String encoded=passwords.encode(newPassword);
        return tx.execute(status -> {
            var locked=db.require("SELECT password_hash,status,role,must_change_password FROM app_user WHERE id=? FOR UPDATE",userId);
            if (!"ACTIVE".equals(locked.get("status")) || !currentHash.equals(locked.get("password_hash"))
                || (forcedDefaultChange && (!Store.bool(locked.get("must_change_password"))
                    || !Set.of("TEACHER", "ADMIN").contains(locked.get("role"))))) {
                throw unauthenticated("WRONG_OLD_PASSWORD","原密码错误");
            }
            db.run("UPDATE app_user SET password_hash=?,must_change_password=FALSE WHERE id=?",encoded,userId);
            db.run("UPDATE auth_session SET revoked=TRUE WHERE user_id=?",userId);
            return "STUDENT".equals(locked.get("role")) ? Map.of("loginRequired",true) : issue(userId);
        });
    }

    private Map<String, Object> issue(String userId) {
        String access = Tokens.random();
        String refresh = Tokens.random();
        Instant accessExp = Instant.now().plus(accessMinutes, ChronoUnit.MINUTES);
        Instant refreshExp = Instant.now().plus(refreshDays, ChronoUnit.DAYS);
        db.run("""
            INSERT INTO auth_session(id,user_id,access_digest,refresh_digest,access_expires,refresh_expires)
            VALUES(?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), userId, Tokens.sha256(access), Tokens.sha256(refresh),
            Timestamp.from(accessExp), Timestamp.from(refreshExp));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("user", me(userId));
        data.put("accessToken", access);
        data.put("refreshToken", refresh);
        data.put("tokenType", "Bearer");
        data.put("expiresIn", accessMinutes * 60);
        return data;
    }

    private static String text(Map<String, Object> input, String field, int max, boolean required) {
        Object value = input.get(field);
        if (!(value instanceof String text)) throw validation(field, "必须为文本");
        String result = text.strip();
        if (required && result.isEmpty() || result.length() > max) throw validation(field, "长度必须为 1 至 " + max + " 个字符");
        return result;
    }

    private static String raw(Map<String, Object> input, String field) {
        Object value = input.get(field);
        if (!(value instanceof String text) || text.isEmpty()) throw validation(field, "不能为空");
        return text;
    }
}
