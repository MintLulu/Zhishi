package cn.zhishi.account;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import cn.zhishi.common.AccountLockout;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * AuthService 白盒测试（基本路径法 + TDD 风格）。
 *
 * <p>覆盖「注册与登录」模块的六个子模块：注册、登录、鉴权、改密、身份、注销。对每个模块
 * 画出流图、计算环复杂度 V(G)、列出独立路径，并为每条独立路径编写一个 Given/When/Then 用例。
 *
 * <p>约定：每个「校验点」（可能改变控制流走向的判定 / 会抛异常的校验调用，如 {@code text}/
 * {@code raw}/{@code PasswordRules}/{@code LoginRules}/事务内二次校验）计为一个判定节点，
 * 故 {@code V(G) = 判定节点数 + 1}。密码的字符集、72 字节、默认密码等底层细分由
 * {@link PasswordRulesTest}/{@link LoginRulesTest} 覆盖，这里只把它们当作一个判定节点。
 *
 * <pre>
 * 模块            V(G)  独立路径    测试用例
 * register          6  R1..R6      register* (6)
 * login             7  L1..L7      login* (9)
 * authenticate      2  A1..A2      authenticate* (2)
 * changePassword    8  C1..C8      changePassword* (8)
 * me                2  M1..M2      me* (2)
 * logout            1  O1          logoutRevokesSession
 * </pre>
 */
class AuthServiceTest {
    private static final String UID = "00000000-0000-0000-0000-000000000001";
    private static final String SQL_ACCOUNT =
        "SELECT id,password_hash,password_setup_digest,status FROM app_user WHERE account_norm=?";
    private static final String SQL_ACTIVE =
        "SELECT id,status,password_hash FROM app_user WHERE id=? FOR UPDATE";
    private static final String SQL_ME =
        "SELECT id,account_norm,display_name,role,status,must_change_password FROM app_user WHERE id=?";
    private static final String SQL_PW =
        "SELECT password_hash,status,role,must_change_password FROM app_user WHERE id=?";
    private static final String SQL_PW_LOCK =
        "SELECT password_hash,status,role,must_change_password FROM app_user WHERE id=? FOR UPDATE";
    private static final String UPDATE_PW =
        "UPDATE app_user SET password_hash=?,must_change_password=FALSE,password_setup_digest=NULL WHERE id=?";
    private static final String REVOKE_OTHERS =
        "UPDATE auth_session SET revoked=TRUE WHERE user_id=? AND revoked=FALSE AND id<>?";
    private static final String REVOKE_ALL =
        "UPDATE auth_session SET revoked=TRUE WHERE user_id=?";

    private final Store db = mock(Store.class);
    private final PasswordEncoder passwords = new BCryptPasswordEncoder(4);
    private final TransactionTemplate tx = new TransactionTemplate(new FixtureTransactions());
    private final AccountLockout lockout = new AccountLockout();
    private final AuthService auth = new AuthService(db, passwords, tx, lockout, 15, 7);

    // ─── 注册 register：V(G)=6（托管字段 / 账号 / 昵称 / 密码 / 重复账号） ───

    @Test
    @DisplayName("注册 R1：合法输入 → 写入 STUDENT/ACTIVE 账号，返回 accepted")
    void registerCreatesActiveStudent() {
        // When
        Map<String, Object> result = auth.register(Map.of(
            "account", "  Student@Example.com ", "displayName", "小明", "password", "ValidPass123!"));

        // Then 账号被规范化，角色/状态硬编码为 STUDENT/ACTIVE
        verify(db).run(argThat(sql -> sql.startsWith("INSERT INTO app_user")
                && sql.contains("'STUDENT'") && sql.contains("'ACTIVE'")),
            anyString(), eq("student@example.com"), eq("小明"), anyString());
        assertEquals(Boolean.TRUE, result.get("accepted"));
    }

    @Test
    @DisplayName("注册 R2：携带服务端托管字段 → 400 VALIDATION_ERROR")
    void registerRejectsServerManagedFields() {
        for (String key : List.of("role", "status", "userId", "passwordHash")) {
            ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.register(Map.of(
                key, "hacker", "account", "student1", "displayName", "小明", "password", "ValidPass123!")));
            assertEquals(400, problem.status);
            assertEquals("VALIDATION_ERROR", problem.code);
            assertEquals(key, problem.details.get(0).get("field"));
        }
        verify(db, never()).run(startsWith("INSERT INTO app_user"), any(Object[].class));
    }

    @Test
    @DisplayName("注册 R3：账号缺失/空白 → 400 VALIDATION_ERROR")
    void registerRejectsInvalidAccount() {
        assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("displayName", "小明", "password", "ValidPass123!")));
        assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("account", "   ", "displayName", "小明", "password", "ValidPass123!")));
    }

    @Test
    @DisplayName("注册 R4：昵称空白/系统保留 → 400")
    void registerRejectsInvalidDisplayName() {
        assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("account", "student1", "displayName", "   ", "password", "ValidPass123!")));
        ApiProblem reserved = assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("account", "student1", "displayName", "超级管理员", "password", "ValidPass123!")));
        assertEquals(400, reserved.status);
    }

    @Test
    @DisplayName("注册 R5：密码弱/默认 → 400 VALIDATION_ERROR")
    void registerRejectsInvalidPassword() {
        assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("account", "student1", "displayName", "小明", "password", "short")));
        ApiProblem defaultPw = assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("account", "student1", "displayName", "小明", "password", "12345678")));
        assertTrue(defaultPw.getMessage().contains("默认密码"), defaultPw.getMessage());
    }

    @Test
    @DisplayName("注册 R6：账号重复 → 409 ACCOUNT_EXISTS（显式失败，避免误报成功）")
    void registerRejectsDuplicateAccount() {
        // Given INSERT 违反账号唯一约束
        when(db.run(startsWith("INSERT INTO app_user"), any(), any(), any(), any()))
            .thenThrow(new DuplicateKeyException("duplicate"));

        // When + Then 重复注册显式失败，避免前端误报“注册成功”
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> auth.register(Map.of("account", "dup", "displayName", "小明", "password", "ValidPass123!")));
        assertEquals(409, problem.status);
        assertEquals("ACCOUNT_EXISTS", problem.code);
    }

    // ─── 登录 login：V(G)=7（账号 / 锁定 / 密码存在 / 密码超长 / 首次校验 / 事务内二次校验） ───

    @Test
    @DisplayName("登录 L1：合法凭据 → 建立访问会话并签发令牌")
    void loginIssuesSessionAndTokens() {
        String hash = passwords.encode("CorrectPass123!");
        stubLoginAccount("student1", hash, "", "ACTIVE");
        stubStatusRecheck("ACTIVE", hash);
        stubMeAs("STUDENT", "ACTIVE", false);

        Map<String, Object> result = auth.login(Map.of("account", "student1", "password", "CorrectPass123!"));

        // 建立访问会话 + 返回令牌包
        verify(db).run(startsWith("INSERT INTO auth_session"), any(), any(), any(), any(), any(), any());
        assertTokenEnvelope(result);
        assertEquals(Boolean.FALSE, userOf(result).get("mustChangePassword"));
    }

    @Test
    @DisplayName("登录 L1'：初始口令可登录并标记强制改密")
    void loginAcceptsInitialPasswordAndFlagsMustChange() {
        String setupToken = "InitialToken1";
        String hash = passwords.encode("unused-random");
        // 管理员创建/重置后：password_setup_digest=sha256(初始口令)，普通密码不匹配
        stubLoginAccount("student1", hash, Tokens.sha256(setupToken), "ACTIVE");
        stubStatusRecheck("ACTIVE", hash);
        stubMeAs("STUDENT", "ACTIVE", true);

        Map<String, Object> result = auth.login(Map.of("account", "student1", "password", setupToken));

        assertTokenEnvelope(result);
        assertEquals(Boolean.TRUE, userOf(result).get("mustChangePassword"));
    }

    @Test
    @DisplayName("登录 L2：连续失败触发锁定 → 429 TOO_MANY_REQUESTS")
    void loginThrottlesAfterRepeatedFailures() {
        for (int i = 0; i < 8; i++) lockout.recordFailure("student1");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> auth.login(Map.of("account", "student1", "password", "Whatever123!")));

        assertEquals(429, problem.status);
        assertEquals("TOO_MANY_REQUESTS", problem.code);
    }

    @Test
    @DisplayName("登录 L3：账号缺失/空白 → 400")
    void loginRejectsInvalidAccount() {
        assertThrows(ApiProblem.class, () -> auth.login(Map.of("password", "CorrectPass123!")));
    }

    @Test
    @DisplayName("登录 L4：密码缺失 → 400")
    void loginRejectsMissingPassword() {
        assertThrows(ApiProblem.class, () -> auth.login(Map.of("account", "student1")));
    }

    @Test
    @DisplayName("登录 L5：密码超 72 字节 → 400")
    void loginRejectsOversizedPassword() {
        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> auth.login(Map.of("account", "student1", "password", "a".repeat(73))));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("登录 L6：密码错与账号不存在返回同一提示，防止账号枚举")
    void loginHidesAccountExistence() {
        stubLoginAccount("student1", passwords.encode("CorrectPass123!"), "", "ACTIVE");

        ApiProblem wrong = assertThrows(ApiProblem.class,
            () -> auth.login(Map.of("account", "student1", "password", "WrongPass123!")));
        ApiProblem missing = assertThrows(ApiProblem.class,
            () -> auth.login(Map.of("account", "ghost", "password", "Whatever123!")));

        assertEquals("INVALID_CREDENTIALS", wrong.code);
        assertEquals("账号或密码错误", wrong.getMessage());
        assertEquals(wrong.getMessage(), missing.getMessage());
        assertEquals(wrong.code, missing.code);
    }

    @Test
    @DisplayName("登录 L6'：停用账号无法登录（与密码错同提示）")
    void loginRejectsDisabledAccount() {
        stubLoginAccount("student1", passwords.encode("CorrectPass123!"), "", "DISABLED");

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> auth.login(Map.of("account", "student1", "password", "CorrectPass123!")));

        assertEquals("INVALID_CREDENTIALS", problem.code);
        assertEquals("账号或密码错误", problem.getMessage());
    }

    @Test
    @DisplayName("登录 L7：事务内二次校验（并发改密）→ 401 TOKEN_EXPIRED")
    void loginRechecksInsideTransaction() {
        stubLoginAccount("student1", passwords.encode("CorrectPass123!"), "", "ACTIVE");
        // FOR UPDATE 行返回不同哈希，模拟并发改密后原凭据失效
        when(db.find(eq(SQL_ACTIVE), eq(UID))).thenReturn(Optional.of(Map.of(
            "id", UID, "status", "ACTIVE", "password_hash", passwords.encode("SomeoneElse1"))));

        ApiProblem problem = assertThrows(ApiProblem.class,
            () -> auth.login(Map.of("account", "student1", "password", "CorrectPass123!")));

        assertEquals("TOKEN_EXPIRED", problem.code);
        verify(db, never()).run(startsWith("INSERT INTO auth_session"), any(), any(), any(), any(), any(), any());
    }

    // ─── 鉴权 authenticate：V(G)=2（会话有效且账号 ACTIVE / 其它） ───

    @Test
    @DisplayName("鉴权 A1：有效会话 → 返回 CurrentUser（含会话 ID）")
    void authenticateReturnsCurrentUser() {
        when(db.find(contains("s.access_digest"), eq(Tokens.sha256("access-token"))))
            .thenReturn(Optional.of(Map.of(
                "id", UID, "role", "STUDENT", "status", "ACTIVE",
                "must_change_password", true, "session_id", "session-1")));

        Optional<CurrentUser> user = auth.authenticate("access-token");

        assertTrue(user.isPresent());
        assertEquals(UID, user.get().id());
        assertEquals("STUDENT", user.get().role());
        assertTrue(user.get().active());
        assertTrue(user.get().mustChangePassword());
        assertEquals("session-1", user.get().sessionId());
    }

    @Test
    @DisplayName("鉴权 A2：停用/撤销会话 → 返回空（SQL 强制 ACTIVE 且未撤销）")
    void authenticateRejectsDisabledOrRevokedSession() {
        when(db.find(contains("s.access_digest"), any())).thenReturn(Optional.empty());

        assertTrue(auth.authenticate("bogus").isEmpty());

        // 鉴权 SQL 必须同时约束 u.status='ACTIVE' 与 s.revoked=FALSE，
        // 否则被禁用账号的旧会话仍能继续访问系统。
        verify(db).find(argThat(sql ->
            sql.contains("u.status='ACTIVE'") && sql.contains("s.revoked=FALSE") && sql.contains("s.access_digest=?")),
            any());
    }

    // ─── 改密 changePassword：V(G)=8（原密码超长 / 校验 / 新密码 / 确认 / 新旧 / 事务内二次校验 / 会话分支） ───

    @Test
    @DisplayName("改密 C1：强制改密（管理员初始口令首登）→ 更新哈希、清除标记、保留当前会话")
    void forcedChangeClearsFlagAndKeepsCurrentSession() {
        stubPwAs(passwords.encode("InitialToken1"), "ACTIVE", true);

        Map<String, Object> result = auth.changePassword(UID, "session-current", Map.of(
            "newPassword", "NewPass123!", "confirmPassword", "NewPass123!"));

        assertEquals(Boolean.FALSE, result.get("loginRequired"));
        verify(db).run(eq(UPDATE_PW), anyString(), eq(UID));
        verify(db).run(eq(REVOKE_OTHERS), eq(UID), eq("session-current"));
        verify(db, never()).run(eq(REVOKE_ALL), eq(UID));
    }

    @Test
    @DisplayName("改密 C2：会话 ID 缺失 → 兜底注销全部会话")
    void changePasswordWithoutSessionRevokesAll() {
        stubPwAs(passwords.encode("OldPass123!"), "ACTIVE", false);

        auth.changePassword(UID, " ", Map.of(
            "oldPassword", "OldPass123!", "newPassword", "NewPass123!", "confirmPassword", "NewPass123!"));

        verify(db).run(eq(REVOKE_ALL), eq(UID));
    }

    @Test
    @DisplayName("改密 C3：原密码超 72 字节 → 400")
    void changePasswordRejectsOversizedOldPassword() {
        ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "a".repeat(73), "newPassword", "NewPass123!", "confirmPassword", "NewPass123!")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("改密 C4：原密码错误/账号非 ACTIVE → 401 WRONG_OLD_PASSWORD")
    void changePasswordRejectsWrongOldPassword() {
        stubPwAs(passwords.encode("RightOld1!"), "ACTIVE", false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "WrongOld1!", "newPassword", "NewPass123!", "confirmPassword", "NewPass123!")));

        assertEquals(401, problem.status);
        assertEquals("WRONG_OLD_PASSWORD", problem.code);
    }

    @Test
    @DisplayName("改密 C5：新密码弱/默认 → 400")
    void changePasswordRejectsInvalidNewPassword() {
        stubPwAs(passwords.encode("OldPass123!"), "ACTIVE", false);

        assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "OldPass123!", "newPassword", "short", "confirmPassword", "short")));
        ApiProblem defaultPw = assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "OldPass123!", "newPassword", "12345678", "confirmPassword", "12345678")));
        assertTrue(defaultPw.getMessage().contains("默认密码"), defaultPw.getMessage());
    }

    @Test
    @DisplayName("改密 C6：两次新密码不一致 → 400")
    void changePasswordRejectsMismatchedConfirmation() {
        stubPwAs(passwords.encode("OldPass123!"), "ACTIVE", false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "OldPass123!", "newPassword", "NewPass123!", "confirmPassword", "Different1!")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("改密 C7：新密码与原密码相同 → 400")
    void changePasswordRejectsSamePassword() {
        stubPwAs(passwords.encode("OldPass123!"), "ACTIVE", false);

        ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "OldPass123!", "newPassword", "OldPass123!", "confirmPassword", "OldPass123!")));
        assertEquals(400, problem.status);
    }

    @Test
    @DisplayName("改密 C8：事务内二次校验（并发改密）→ 401 WRONG_OLD_PASSWORD")
    void changePasswordRechecksHashInsideTransaction() {
        stubPwAs(passwords.encode("OldPass123!"), "ACTIVE", false);
        when(db.require(eq(SQL_PW_LOCK), eq(UID))).thenReturn(Map.of(
            "password_hash", passwords.encode("SomeoneElse1"), "status", "ACTIVE",
            "role", "STUDENT", "must_change_password", false));

        ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.changePassword(UID, "session-current", Map.of(
            "oldPassword", "OldPass123!", "newPassword", "NewPass123!", "confirmPassword", "NewPass123!")));

        assertEquals("WRONG_OLD_PASSWORD", problem.code);
        verify(db, never()).run(eq(UPDATE_PW), anyString(), eq(UID));
    }

    // ─── 身份 me：V(G)=2（用户存在 / 不存在） ───

    @Test
    @DisplayName("身份 M1：返回本人身份与强制改密标记")
    void meReturnsIdentity() {
        stubMeAs("STUDENT", "ACTIVE", true);

        Map<String, Object> me = auth.me(UID);

        assertEquals("student@example.com", me.get("account"));
        assertEquals("小明", me.get("displayName"));
        assertEquals("STUDENT", me.get("role"));
        assertEquals("ACTIVE", me.get("status"));
        assertEquals(Boolean.TRUE, me.get("mustChangePassword"));
    }

    @Test
    @DisplayName("身份 M2：用户不存在 → 404")
    void meRejectsMissingUser() {
        when(db.require(eq(SQL_ME), eq(UID))).thenThrow(cn.zhishi.common.ApiSupport.notFound());

        ApiProblem problem = assertThrows(ApiProblem.class, () -> auth.me(UID));
        assertEquals(404, problem.status);
    }

    // ─── 注销 logout：V(G)=1 ───

    @Test
    @DisplayName("注销 O1：按访问令牌摘要撤销当前会话")
    void logoutRevokesSession() {
        auth.logout("access-token");

        verify(db).run(eq("UPDATE auth_session SET revoked=TRUE WHERE access_digest=? AND revoked=FALSE"),
            eq(Tokens.sha256("access-token")));
    }

    // ─── helpers ───

    private void stubLoginAccount(String accountNorm, String passwordHash, String setupDigest, String status) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", UID);
        row.put("password_hash", passwordHash);
        row.put("password_setup_digest", setupDigest);
        row.put("status", status);
        when(db.find(eq(SQL_ACCOUNT), eq(accountNorm))).thenReturn(Optional.of(row));
    }

    private void stubStatusRecheck(String status, String passwordHash) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", UID);
        row.put("status", status);
        row.put("password_hash", passwordHash);
        when(db.find(eq(SQL_ACTIVE), eq(UID))).thenReturn(Optional.of(row));
    }

    private void stubPwAs(String passwordHash, String status, boolean mustChange) {
        Map<String, Object> row = Map.of(
            "password_hash", passwordHash, "status", status, "role", "STUDENT", "must_change_password", mustChange);
        when(db.require(eq(SQL_PW), eq(UID))).thenReturn(row);
        when(db.require(eq(SQL_PW_LOCK), eq(UID))).thenReturn(row);
    }

    private void stubMeAs(String role, String status, boolean mustChange) {
        when(db.require(eq(SQL_ME), eq(UID))).thenReturn(userRow(role, status, mustChange));
    }

    private static Map<String, Object> userRow(String role, String status, boolean mustChange) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", UID);
        row.put("account_norm", "student@example.com");
        row.put("display_name", "小明");
        row.put("role", role);
        row.put("status", status);
        row.put("must_change_password", mustChange);
        return row;
    }

    private static void assertTokenEnvelope(Map<String, Object> result) {
        assertEquals("Bearer", result.get("tokenType"));
        assertEquals(900, result.get("expiresIn"));
        assertTrue(((String) result.get("accessToken")).matches("[0-9a-f]{64}"));
        assertTrue(((String) result.get("refreshToken")).matches("[0-9a-f]{64}"));
        assertTrue(result.get("user") instanceof Map);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> userOf(Map<String, Object> result) {
        return (Map<String, Object>) result.get("user");
    }

    private static final class FixtureTransactions extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object context, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    }
}
